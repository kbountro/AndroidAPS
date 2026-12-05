package app.aaps.plugins.aps.openAPSSMB

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * The phone's steps, from its own step counter, in 5-minute blocks (for the 5- to 180-minute counts) and in minutes (for
 * the AutoISF activity curve), and the watch's steps per minute as the AAPS watch app sends them (for the curve when the
 * watch is the step source). The step sensor writes on the main thread while the loop reads on its own, so every access
 * goes through this object's lock.
 */
object StepService : SensorEventListener {

    private const val TAG = "StepService"
    private const val FIVE_MINUTES_MS = 300_000L
    private const val ONE_MINUTE_MS = 60_000L

    /** 24 hours of 5-minute blocks. */
    const val BLOCKS_TO_KEEP = 288

    /** 24 hours of minutes: the AutoISF activity curve reads every completed minute since it last ran. */
    const val MINUTES_TO_KEEP = 1440

    /**
     * The AAPS watch app sends its last completed minutes every 40 seconds: the activity curve waits for them, but not for
     * longer than this many minutes, after which minutes the watch has not sent count as no steps.
     */
    const val WATCH_WAIT_MINUTES = 3

    private var previousStepCount = -1
    private val stepsMap = LinkedHashMap<Long, Int>()
    private val minutesMap = LinkedHashMap<Long, Int>()

    /** Steps per minute from the AAPS watch app, as it sent them. */
    private val watchMinutesMap = LinkedHashMap<Long, Int>()

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        Log.i(TAG, "onAccuracyChanged: Sensor: $sensor; accuracy: $accuracy")
    }

    /** The 5-minute block [timeMs] falls in; blocks are centred on the 5-minute marks. */
    private fun blockAt(timeMs: Long): Long = (timeMs / FIVE_MINUTES_MS.toDouble()).roundToLong()

    /** The minute [timeMs] falls in; minutes are centred on the minute marks. */
    private fun minuteAt(timeMs: Long): Long = (timeMs / ONE_MINUTE_MS.toDouble()).roundToLong()

    /** The 5-minute block being filled now. */
    fun currentBlock(): Long = blockAt(System.currentTimeMillis())

    /** The minute being filled now. */
    fun currentMinute(): Long = minuteAt(System.currentTimeMillis())

    override fun onSensorChanged(sensorEvent: SensorEvent?) {
        sensorEvent ?: return
        recordStepCount(sensorEvent.values[0].toInt(), System.currentTimeMillis())
    }

    /** Adds the steps since the sensor's previous running total, [stepCount], to the block and the minute of [timeMs]. */
    @Synchronized
    internal fun recordStepCount(stepCount: Int, timeMs: Long) {
        val now = blockAt(timeMs)
        val minute = minuteAt(timeMs)
        if (previousStepCount >= 0) {
            // The running total counts from boot: should it ever start again, count nothing rather than a negative block.
            val recentStepCount = max(0, stepCount - previousStepCount)
            stepsMap[now] = (stepsMap[now] ?: 0) + recentStepCount
            minutesMap[minute] = (minutesMap[minute] ?: 0) + recentStepCount
        }
        previousStepCount = stepCount

        if (stepsMap.size > BLOCKS_TO_KEEP) {
            val removeBefore = now - BLOCKS_TO_KEEP
            stepsMap.entries.removeIf { it.key < removeBefore }
        }
        if (minutesMap.size > MINUTES_TO_KEEP) {
            val removeBefore = minute - MINUTES_TO_KEEP
            minutesMap.entries.removeIf { it.key < removeBefore }
        }
    }

    /**
     * Takes the watch's counts for its last completed minutes, [steps], oldest first, the last one for minute [lastMinute].
     * A completed minute's count is final, so the copies every message repeats change nothing; a lower count for a
     * minute already held only comes from a restarted watch app that has forgotten it, and is ignored.
     */
    @Synchronized
    fun recordWatchMinutes(lastMinute: Long, steps: List<Int>) {
        if (steps.isEmpty() || lastMinute <= 0) return
        steps.forEachIndexed { i, n ->
            val minute = lastMinute - steps.size + 1 + i
            watchMinutesMap[minute] = max(watchMinutesMap[minute] ?: 0, n)
        }
        if (watchMinutesMap.size > MINUTES_TO_KEEP) {
            val removeBefore = (watchMinutesMap.keys.maxOrNull() ?: lastMinute) - MINUTES_TO_KEEP
            watchMinutesMap.entries.removeIf { it.key < removeBefore }
        }
    }

    /** The latest minute the watch has sent, or null if it has sent none. */
    @Synchronized
    fun latestWatchMinute(): Long? = watchMinutesMap.keys.maxOrNull()

    /** Forgets everything, as at app start. */
    @Synchronized
    internal fun clear() {
        stepsMap.clear()
        minutesMap.clear()
        watchMinutesMap.clear()
        previousStepCount = -1
    }

    @Synchronized
    fun getRecentStepCount5Min(): Int = stepsMap[currentBlock() - 1] ?: 0

    @Synchronized
    fun getRecentStepCount10Min(): Int = stepsMap[currentBlock() - 2] ?: 0

    @Synchronized
    fun getRecentStepCount15Min(): Int = stepsMap[currentBlock() - 3] ?: 0

    fun getRecentStepCount30Min(): Int = stepsInLastBlocks(6, System.currentTimeMillis())

    fun getRecentStepCount60Min(): Int = stepsInLastBlocks(12, System.currentTimeMillis())

    fun getRecentStepCount180Min(): Int = stepsInLastBlocks(36, System.currentTimeMillis())

    /** Steps in the block of [timeMs] and the [numberOf5MinIncrements] - 1 before it. */
    @Synchronized
    internal fun stepsInLastBlocks(numberOf5MinIncrements: Int, timeMs: Long): Int {
        val after = blockAt(timeMs) - numberOf5MinIncrements
        return stepsMap.entries.sumOf { if (it.key > after) it.value else 0 }
    }

    /** The completed minutes after [afterMinute] that have steps, as (minute, steps), oldest first: the phone's, or the watch's. */
    @Synchronized
    fun completedMinutesAfter(afterMinute: Long, fromWatch: Boolean = false, timeMs: Long = System.currentTimeMillis()): List<Pair<Long, Int>> {
        val current = minuteAt(timeMs)
        return (if (fromWatch) watchMinutesMap else minutesMap).entries
            .filter { it.key > afterMinute && it.key < current && it.value > 0 }.sortedBy { it.key }.map { it.key to it.value }
    }
}
