package app.aaps.plugins.aps.openAPSSMB

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * The phone's steps in 5-minute blocks. The step sensor writes on the main thread while the loop reads on its own, so
 * every access goes through this object's lock.
 */
object StepService : SensorEventListener {

    private const val TAG = "StepService"
    private const val FIVE_MINUTES_MS = 300_000L

    /** 24 hours of blocks: the AutoISF activity curve reads every completed block since it last ran. */
    const val BLOCKS_TO_KEEP = 288

    private var previousStepCount = -1
    private val stepsMap = LinkedHashMap<Long, Int>()

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        Log.i(TAG, "onAccuracyChanged: Sensor: $sensor; accuracy: $accuracy")
    }

    /** The block [timeMs] falls in; blocks are centred on the 5-minute marks. */
    private fun blockAt(timeMs: Long): Long = (timeMs / FIVE_MINUTES_MS.toDouble()).roundToLong()

    /** The block being filled now. */
    fun currentBlock(): Long = blockAt(System.currentTimeMillis())

    override fun onSensorChanged(sensorEvent: SensorEvent?) {
        sensorEvent ?: return
        recordStepCount(sensorEvent.values[0].toInt(), System.currentTimeMillis())
    }

    /** Adds the steps since the sensor's previous running total, [stepCount], to the block of [timeMs]. */
    @Synchronized
    internal fun recordStepCount(stepCount: Int, timeMs: Long) {
        val now = blockAt(timeMs)
        if (previousStepCount >= 0) {
            // The running total counts from boot: should it ever start again, count nothing rather than a negative block.
            val recentStepCount = max(0, stepCount - previousStepCount)
            stepsMap[now] = (stepsMap[now] ?: 0) + recentStepCount
        }
        previousStepCount = stepCount

        if (stepsMap.size > BLOCKS_TO_KEEP) {
            val removeBefore = now - BLOCKS_TO_KEEP
            stepsMap.entries.removeIf { it.key < removeBefore }
        }
    }

    /** Forgets everything, as at app start. */
    @Synchronized
    internal fun clear() {
        stepsMap.clear()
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

    /** The completed blocks after [afterBlock] that have steps, as (block, steps), oldest first. */
    @Synchronized
    fun completedBlocksAfter(afterBlock: Long, timeMs: Long = System.currentTimeMillis()): List<Pair<Long, Int>> {
        val current = blockAt(timeMs)
        return stepsMap.entries.filter { it.key > afterBlock && it.key < current }.sortedBy { it.key }.map { it.key to it.value }
    }
}
