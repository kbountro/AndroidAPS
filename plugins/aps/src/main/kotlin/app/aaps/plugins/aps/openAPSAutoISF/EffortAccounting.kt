package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.IobTotal
import kotlin.math.roundToLong

/**
 * The activity curve's effort part as the loop counts it: the working muscle's insulin-free glucose uptake as the CGM
 * shows it (ActivityCurve.effortSeen, the uptake in blood a CGM lag later), taken as insulin activity, so that the glucose
 * it takes up is explained where it happens rather than left in the deviations, and so that what is still to come is in
 * the predictions and the insulin on board.
 *
 * A cut basal rate would not do: insulin withheld now acts an hour and more later, while the uptake comes and goes with
 * the effort itself. The forecast is the curve's own course if the activity stopped now (ActivityCurve.effortForecast):
 * the loop predicts as if nothing new happens, for insulin and carbs alike, and every run starts again from the pools
 * as they are, so a walk that goes on is counted as it goes on.
 *
 * The glucose is turned into insulin with the ISF the loop itself turns insulin back into glucose with (determine_basal's
 * sens), so the glucose comes out the same whatever that ISF is: dividing on the way in and multiplying on the way out
 * cancel. Only the insulin it is worth changes, more when insulin works less.
 */
internal object EffortAccounting {

    /** The minutes in each of the loop's 5-minute prediction steps. */
    private const val STEP_MINUTES = 5

    /**
     * The glucose the effort takes up in each minute ahead, mg/dL: minute m runs from m to m + 1 minutes from now, the
     * mean of [forecast]'s rates (mg/dL per hour, a minute apart) at its ends, over 60.
     */
    fun perMinute(forecast: DoubleArray): DoubleArray =
        DoubleArray(maxOf(0, forecast.size - 1)) { m -> (forecast[m] + forecast[m + 1]) / 2.0 / 60.0 }

    /** The glucose still to come from [forecast], mg/dL: all of [perMinute]. */
    fun toCome(forecast: DoubleArray): Double = perMinute(forecast).sum()

    /**
     * [iobArray], the loop's insulin on board now and every 5 minutes ahead, with the effort added as insulin: at each
     * entry, [forecast]'s glucose over its 5 minutes as activity (so that the loop's BGI, -activity * [sens] * 5, takes it)
     * and its glucose from then on as insulin on board, both over [sens]; the same for the zero-temp projection, which the
     * effort does not depend on. The entries' minutes ahead are read from their times. [iobArray] itself is left as it is.
     * Without an uptake to come, or without a usable [sens], [iobArray] comes back unchanged.
     */
    fun withEffort(iobArray: Array<IobTotal>, forecast: DoubleArray, sens: Double): Array<IobTotal> {
        if (iobArray.isEmpty() || !(sens > 0.0) || sens.isInfinite()) return iobArray
        val glucose = perMinute(forecast)
        // still[m]: the glucose from minute m on
        val still = DoubleArray(glucose.size + 1)
        for (m in glucose.indices.reversed()) still[m] = still[m + 1] + glucose[m]
        if (!(still[0] > 0.0)) return iobArray
        val start = iobArray[0].time
        return Array(iobArray.size) { i ->
            val entry = iobArray[i]
            val ahead = ((entry.time - start) / 60_000.0).roundToLong().coerceIn(0L, glucose.size.toLong()).toInt()
            val inStep = still[ahead] - still[minOf(glucose.size, ahead + STEP_MINUTES)]
            val activity = inStep / STEP_MINUTES / sens
            val iob = still[ahead] / sens
            entry.copy(
                iob = entry.iob + iob,
                activity = entry.activity + activity,
                iobWithZeroTemp = entry.iobWithZeroTemp?.let { it.copy(iob = it.iob + iob, activity = it.activity + activity) }
            )
        }
    }
}
