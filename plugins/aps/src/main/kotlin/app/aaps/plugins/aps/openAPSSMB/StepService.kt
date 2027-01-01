package app.aaps.plugins.aps.openAPSSMB

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.Log
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
     * The AAPS watch app sends its last completed minutes every 40 seconds while it is awake, and a watch that sleeps hands
     * its steps over when it wakes, placed back at the minutes they were taken: the activity curve waits for them, but not
     * for longer than this many minutes, after which minutes the watch has not sent count as no steps.
     */
    const val WATCH_WAIT_MINUTES = 10

    /** A step counter event stamped longer ago than this is taken as stamped on another clock ([eventTimeMs]). */
    private const val MAX_EVENT_AGE_MS = 3_600_000L

    /** Whether the phone's step counter feeds this object, and if not, why ([listen]). */
    enum class Sensing { NOT_STARTED, NO_PERMISSION, NO_SENSOR, REFUSED, LISTENING }

    @Volatile var sensing = Sensing.NOT_STARTED
        private set
    private val sensingLock = Any()

    private var previousStepCount = -1
    private var previousStepTimeMs = 0L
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
    internal fun minuteAt(timeMs: Long): Long = (timeMs / ONE_MINUTE_MS.toDouble()).roundToLong()

    /** The 5-minute block being filled now. */
    fun currentBlock(): Long = blockAt(System.currentTimeMillis())

    /** The minute being filled now. */
    fun currentMinute(): Long = minuteAt(System.currentTimeMillis())

    /**
     * Starts listening to the phone's step counter, unless it already does, and notes in [sensing] how it went. Android
     * hands the step counter only to an app that holds the Physical activity permission, and does not start it later by
     * itself once the permission comes, so this is called at app start and again on every loop run.
     */
    fun listen(context: Context) {
        synchronized(sensingLock) {
            if (sensing == Sensing.LISTENING) return
            val result = startListening(context)
            if (result != sensing) Log.i(TAG, "Step counter: $result")
            sensing = result
        }
    }

    private fun startListening(context: Context): Sensing {
        if (context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return Sensing.NO_PERMISSION
        val sensorManager = context.getSystemService(SensorManager::class.java) ?: return Sensing.NO_SENSOR
        val stepCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return Sensing.NO_SENSOR
        return if (sensorManager.registerListener(this, stepCounter, SensorManager.SENSOR_DELAY_NORMAL)) Sensing.LISTENING else Sensing.REFUSED
    }

    override fun onSensorChanged(sensorEvent: SensorEvent?) {
        sensorEvent ?: return
        recordStepCount(sensorEvent.values[0].toInt(), eventTimeMs(sensorEvent.timestamp, SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()))
    }

    /**
     * The clock time of a step counter event stamped [eventNanos] on the time since boot, which reads [elapsedNanos] when
     * the clock reads [nowMs]: the time of the event's last step. A sleeping phone's step counter keeps counting and hands
     * over its events when the phone wakes, minutes later, so the time they arrive says little. [nowMs] for a stamp that
     * cannot be on that clock: in the future, or more than [MAX_EVENT_AGE_MS] ago.
     */
    internal fun eventTimeMs(eventNanos: Long, elapsedNanos: Long, nowMs: Long): Long {
        val ageMs = (elapsedNanos - eventNanos) / 1_000_000
        return if (ageMs in 0..MAX_EVENT_AGE_MS) nowMs - ageMs else nowMs
    }

    /**
     * Adds the steps since the sensor's previous running total, [stepCount], counted at [timeMs]. Steps counted within a
     * minute of the previous total go to the minute of [timeMs]. Steps that come later than that may have been taken at
     * any time since: a phone whose step counter keeps no events while it sleeps hands over in one go what it counted
     * meanwhile. They are spread evenly over the time since the previous total (the last 24 hours at most), rather than
     * put in one minute, where they would read as a burst far above the pace walked.
     */
    @Synchronized
    internal fun recordStepCount(stepCount: Int, timeMs: Long) {
        if (previousStepCount >= 0) {
            // The running total counts from boot: should it ever start again, count nothing rather than a negative block.
            val recentStepCount = max(0, stepCount - previousStepCount)
            val from = if (timeMs - previousStepTimeMs > ONE_MINUTE_MS) max(previousStepTimeMs, timeMs - MINUTES_TO_KEEP * ONE_MINUTE_MS) else timeMs
            for ((minute, steps) in spread(recentStepCount, from, timeMs)) {
                minutesMap[minute] = (minutesMap[minute] ?: 0) + steps
                val block = (minute / 5.0).roundToLong() // the block the whole minute lies in: both are centred on their marks
                stepsMap[block] = (stepsMap[block] ?: 0) + steps
            }
        }
        previousStepCount = stepCount
        previousStepTimeMs = timeMs

        val now = blockAt(timeMs)
        val minute = minuteAt(timeMs)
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
     * [steps] spread evenly over the time after [fromMs] up to [toMs], as (minute, steps) for each minute that gets any,
     * adding up to [steps]; all of them in the minute of [toMs] when that time is empty.
     */
    private fun spread(steps: Int, fromMs: Long, toMs: Long): List<Pair<Long, Int>> {
        if (steps <= 0) return emptyList()
        if (toMs <= fromMs) return listOf(minuteAt(toMs) to steps)
        val span = (toMs - fromMs).toDouble()
        val result = ArrayList<Pair<Long, Int>>()
        var given = 0
        var minute = minuteAt(fromMs)
        while (true) {
            val end = min(toMs, minute * ONE_MINUTE_MS + ONE_MINUTE_MS / 2) // where this minute ends, or the time does
            val due = if (end == toMs) steps else ((end - fromMs) / span * steps).roundToInt() // rounding the running total
            if (due > given) {
                result += minute to (due - given)
                given = due
            }
            if (end == toMs) return result
            minute++
        }
    }

    /**
     * Takes the watch's counts for its last completed minutes, [steps], oldest first, the last one for minute [lastMinute].
     * A minute's count only grows (steps the watch hands over late are placed back at the minutes they were taken), so
     * the copies every message repeats change nothing; a lower count for a minute already held only comes from a restarted
     * watch app that has forgotten it, and is ignored.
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
        previousStepTimeMs = 0L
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

    /**
     * The first minute held that has steps, the phone's or the watch's, null if none: the minutes are kept in memory,
     * since the app started and for a day at least, so what lies before it is not known here.
     */
    @Synchronized
    fun firstMinute(fromWatch: Boolean = false): Long? = (if (fromWatch) watchMinutesMap else minutesMap).keys.minOrNull()

    /** The completed minutes after [afterMinute] that have steps, as (minute, steps), oldest first: the phone's, or the watch's. */
    @Synchronized
    fun completedMinutesAfter(afterMinute: Long, fromWatch: Boolean = false, timeMs: Long = System.currentTimeMillis()): List<Pair<Long, Int>> {
        val current = minuteAt(timeMs)
        return (if (fromWatch) watchMinutesMap else minutesMap).entries
            .filter { it.key > afterMinute && it.key < current && it.value > 0 }.sortedBy { it.key }.map { it.key to it.value }
    }
}
