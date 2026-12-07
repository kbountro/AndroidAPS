package app.aaps.wear.wearStepCount

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.wear.comm.IntentWearToMobile
import io.reactivex.rxjava3.disposables.Disposable
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class StepCountListener(
    private val ctx: Context,
    private val aapsLogger: AAPSLogger,
    aapsSchedulers: AapsSchedulers
) : SensorEventListener, Disposable {

    private val samplingIntervalMillis = 40_000L

    /** Steps per 5-minute block (blocks centred on the 5-minute marks); guarded by [lock]. */
    private val stepsMap = LinkedHashMap<Long, Int>()
    private val fiveMinutesInMs = 300000
    private val numOf5MinBlocksToKeep = 40

    /** Steps per minute (minutes since the epoch, rounded), for the phone's activity curve; guarded by [lock]. */
    private val minutesMap = LinkedHashMap<Long, Int>()
    private val oneMinuteInMs = 60000
    private val numOfMinutesToKeep = 30

    /** Every message carries this many of the last completed minutes, so that a few lost messages lose no minute. */
    private val numOfMinutesToSend = 10

    /** A step counter event stamped longer ago than this is taken as stamped on another clock ([eventTimeMillis]). */
    private val maxEventAgeMillis = 3_600_000L

    /** The step counter writes on the main thread, the messages are sent from another. */
    private val lock = Any()
    private var previousStepCount = -1
    private var previousStepTimeMillis = 0L
    private var schedule: Disposable? = null
    private var movementDetected = false

    init {
        aapsLogger.info(LTag.WEAR, "Create ${javaClass.simpleName}")
        val sensorManager = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager?
        if (sensorManager == null) {
            aapsLogger.warn(LTag.WEAR, "Cannot get sensor manager to get steps rate readings")
        } else {
            sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        schedule = aapsSchedulers.io.schedulePeriodicallyDirect(
            ::send, samplingIntervalMillis, samplingIntervalMillis, TimeUnit.MILLISECONDS
        )
    }

    var sendStepsRate: (List<EventData.ActionStepsRate>) -> Unit = { stepsList ->
        aapsLogger.info(LTag.WEAR, "sendStepsRate called")
        stepsList.forEach { steps ->
            ctx.startForegroundService(IntentWearToMobile(ctx, steps))
        }
    }

    override fun isDisposed() = schedule == null

    override fun dispose() {
        aapsLogger.info(LTag.WEAR, "Dispose ${javaClass.simpleName}")
        schedule?.dispose()
        (ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager?)?.unregisterListener(this)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        Log.i(LTag.WEAR.name, "onAccuracyChanged: Sensor: $sensor; accuracy: $accuracy")
    }

    /** The 5-minute block [timeMillis] falls in; blocks are centred on the 5-minute marks. */
    private fun blockAt(timeMillis: Long): Long = (timeMillis / fiveMinutesInMs.toDouble()).roundToLong()

    private fun minuteAt(timeMillis: Long): Long = (timeMillis / oneMinuteInMs.toDouble()).roundToLong()

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor?.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                if (event.values[0] > 0) {
                    movementDetected = true
                }
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val limit = 1.0f
                if (event.values.any { kotlin.math.abs(it) > limit }) {
                    movementDetected = true
                }
            }

            Sensor.TYPE_STEP_COUNTER  -> {
                if (movementDetected && event.values.isNotEmpty())
                    recordStepCount(event.values[0].toInt(), eventTimeMillis(event.timestamp, SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()))
            }
        }
    }

    /**
     * The clock time of a step counter event stamped [eventNanos] on the time since boot, which reads [elapsedNanos] when
     * the clock reads [nowMillis]: the time of the event's last step. A watch that sleeps keeps counting steps and hands
     * the events over when it wakes, minutes later, so the time they arrive says little. [nowMillis] for a stamp that
     * cannot be on that clock: in the future, or more than [maxEventAgeMillis] ago.
     */
    @VisibleForTesting
    internal fun eventTimeMillis(eventNanos: Long, elapsedNanos: Long, nowMillis: Long): Long {
        val ageMillis = (elapsedNanos - eventNanos) / 1_000_000
        return if (ageMillis in 0..maxEventAgeMillis) nowMillis - ageMillis else nowMillis
    }

    /**
     * Adds the steps since the step counter's previous running total, [stepCount], counted at [timeMillis]. Steps counted
     * within a minute of the previous total go to the minute of [timeMillis]. Steps that come later than that may have
     * been taken at any time since (a step counter that keeps no events while the watch sleeps hands over in one go what
     * it counted meanwhile), so they are spread evenly over the time since the previous total, rather than put in one
     * minute and one 5-minute block, where they would read as a burst far above the pace walked.
     */
    @VisibleForTesting
    internal fun recordStepCount(stepCount: Int, timeMillis: Long) = synchronized(lock) {
        if (previousStepCount >= 0) {
            // The running total counts from boot: should it ever start again, count nothing rather than negative steps.
            val newSteps = max(0, stepCount - previousStepCount)
            val keptMillis = numOf5MinBlocksToKeep * fiveMinutesInMs.toLong()
            val from = if (timeMillis - previousStepTimeMillis > oneMinuteInMs) max(previousStepTimeMillis, timeMillis - keptMillis) else timeMillis
            for ((minute, steps) in spread(newSteps, from, timeMillis)) {
                minutesMap[minute] = (minutesMap[minute] ?: 0) + steps
                val block = (minute / 5.0).roundToLong() // the block the whole minute lies in: both are centred on their marks
                stepsMap[block] = (stepsMap[block] ?: 0) + steps
            }
        }
        previousStepCount = stepCount
        previousStepTimeMillis = timeMillis

        val minute = minuteAt(timeMillis)
        if (minutesMap.size > numOfMinutesToKeep) {
            val removeBefore = minute - numOfMinutesToKeep
            minutesMap.entries.removeIf { it.key < removeBefore }
        }
        val block = blockAt(timeMillis)
        if (stepsMap.size > numOf5MinBlocksToKeep) {
            val removeBefore = block - numOf5MinBlocksToKeep
            stepsMap.entries.removeIf { it.key < removeBefore }
        }
    }

    /**
     * [steps] spread evenly over the time after [fromMillis] up to [toMillis], as (minute, steps) for each minute that gets
     * any, adding up to [steps]; all of them in the minute of [toMillis] when that time is empty.
     */
    private fun spread(steps: Int, fromMillis: Long, toMillis: Long): List<Pair<Long, Int>> {
        if (steps <= 0) return emptyList()
        if (toMillis <= fromMillis) return listOf(minuteAt(toMillis) to steps)
        val span = (toMillis - fromMillis).toDouble()
        val result = ArrayList<Pair<Long, Int>>()
        var given = 0
        var minute = minuteAt(fromMillis)
        while (true) {
            val end = min(toMillis, minute * oneMinuteInMs + oneMinuteInMs / 2) // where this minute ends, or the time does
            val due = if (end == toMillis) steps else ((end - fromMillis) / span * steps).roundToInt() // rounding the running total
            if (due > given) {
                result += minute to (due - given)
                given = due
            }
            if (end == toMillis) return result
            minute++
        }
    }

    private fun send() {
        send(System.currentTimeMillis())
    }

    private fun getStepsInLast5Min(timeMillis: Long): Int = stepsMap[blockAt(timeMillis) - 1] ?: 0

    private fun getStepsInLast10Min(timeMillis: Long): Int = stepsMap[blockAt(timeMillis) - 2] ?: 0

    private fun getStepsInLast15Min(timeMillis: Long): Int = stepsMap[blockAt(timeMillis) - 3] ?: 0

    private fun getStepsInLast30Min(timeMillis: Long): Int = getStepsInLastXMin(6, timeMillis)

    private fun getStepsInLast60Min(timeMillis: Long): Int = getStepsInLastXMin(12, timeMillis)

    private fun getStepsInLast180Min(timeMillis: Long): Int = getStepsInLastXMin(36, timeMillis)

    @VisibleForTesting
    fun send(timestampMillis: Long) {
        // The last completed minutes, for the phone's activity curve
        val lastMinute = minuteAt(timestampMillis) - 1
        val stepsInLast5Minutes: Int
        val stepsInLast10Minutes: Int
        val stepsInLast15Minutes: Int
        val stepsInLast30Minutes: Int
        val stepsInLast60Minutes: Int
        val stepsInLast180Minutes: Int
        val minuteSteps: List<Int>
        synchronized(lock) {
            stepsInLast5Minutes = getStepsInLast5Min(timestampMillis)
            stepsInLast10Minutes = getStepsInLast10Min(timestampMillis)
            stepsInLast15Minutes = getStepsInLast15Min(timestampMillis)
            stepsInLast30Minutes = getStepsInLast30Min(timestampMillis)
            stepsInLast60Minutes = getStepsInLast60Min(timestampMillis)
            stepsInLast180Minutes = getStepsInLast180Min(timestampMillis)
            minuteSteps = (lastMinute - numOfMinutesToSend + 1..lastMinute).map { minutesMap[it] ?: 0 }
        }

        aapsLogger.debug(LTag.WEAR, "Steps in last 5 minutes: $stepsInLast5Minutes")
        aapsLogger.debug(LTag.WEAR, "Steps in last 10 minutes: $stepsInLast10Minutes")
        aapsLogger.debug(LTag.WEAR, "Steps in last 15 minutes: $stepsInLast15Minutes")
        aapsLogger.debug(LTag.WEAR, "Steps in last 30 minutes: $stepsInLast30Minutes")
        aapsLogger.debug(LTag.WEAR, "Steps in last 60 minutes: $stepsInLast60Minutes")
        aapsLogger.debug(LTag.WEAR, "Steps in last 180 minutes: $stepsInLast180Minutes")

        val device = (Build.MANUFACTURER ?: "unknown") + " " + (Build.MODEL ?: "unknown")

        val stepsList = listOf(
            EventData.ActionStepsRate(
                duration = 5 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = 0,
                steps15min = 0,
                steps30min = 0,
                steps60min = 0,
                steps180min = 0,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            ),
            EventData.ActionStepsRate(
                duration = 10 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = stepsInLast10Minutes,
                steps15min = 0,
                steps30min = 0,
                steps60min = 0,
                steps180min = 0,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            ),
            EventData.ActionStepsRate(
                duration = 15 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = stepsInLast10Minutes,
                steps15min = stepsInLast15Minutes,
                steps30min = 0,
                steps60min = 0,
                steps180min = 0,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            ),
            EventData.ActionStepsRate(
                duration = 30 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = stepsInLast10Minutes,
                steps15min = stepsInLast15Minutes,
                steps30min = stepsInLast30Minutes,
                steps60min = 0,
                steps180min = 0,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            ),
            EventData.ActionStepsRate(
                duration = 60 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = stepsInLast10Minutes,
                steps15min = stepsInLast15Minutes,
                steps30min = stepsInLast30Minutes,
                steps60min = stepsInLast60Minutes,
                steps180min = stepsInLast180Minutes,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            ),
            EventData.ActionStepsRate(
                duration = 180 * 60 * 1000,
                timestamp = timestampMillis,
                steps5min = stepsInLast5Minutes,
                steps10min = stepsInLast10Minutes,
                steps15min = stepsInLast15Minutes,
                steps30min = stepsInLast30Minutes,
                steps60min = stepsInLast60Minutes,
                steps180min = stepsInLast180Minutes,
                device = device,
                minuteSteps = minuteSteps,
                lastMinute = lastMinute
            )
        )
        sendStepsRate(stepsList)
    }

    private fun getStepsInLastXMin(numberOf5MinIncrements: Int, timeMillis: Long): Int {
        var stepCount = 0
        val thirtyMinAgo = blockAt(timeMillis) - numberOf5MinIncrements
        val now = blockAt(timeMillis)
        for (entry in stepsMap.entries) {
            if (entry.key in (thirtyMinAgo + 1)..now) {
                stepCount += entry.value
            }
        }
        return stepCount
    }

}
