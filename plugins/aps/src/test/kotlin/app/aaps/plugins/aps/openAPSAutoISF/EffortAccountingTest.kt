package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.IobTotal
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class EffortAccountingTest {

    private val now = 1_700_000_000_000L

    /** The loop's insulin on board now and every 5 minutes ahead, 4 hours of it, all holding [iob] and [activity]. */
    private fun iobArray(iob: Double = 0.0, activity: Double = 0.0, zeroTemp: Boolean = true) =
        Array(4 * 60 / 5) { i ->
            IobTotal(now + i * 5 * 60_000L, iob = iob, activity = activity).let {
                if (zeroTemp) it.copy(iobWithZeroTemp = IobTotal(it.time, iob = iob, activity = activity)) else it
            }
        }

    /** A steady uptake of [rate] mg/dL per hour that never fades, so that the sums are easy to check. */
    private fun steady(rate: Double, minutes: Int = ActivityCurve.FORECAST_MINUTES) = DoubleArray(minutes + 1) { rate }

    @Test
    fun theGlucoseStillToComeIsTheAreaUnderTheForecast() {
        // 60 mg/dL an hour for 6 hours: 1 mg/dL a minute
        val forecast = steady(60.0)
        assertThat(EffortAccounting.perMinute(forecast).toList()).hasSize(ActivityCurve.FORECAST_MINUTES)
        assertThat(EffortAccounting.perMinute(forecast).toList().all { it == 1.0 }).isTrue()
        assertThat(EffortAccounting.toCome(forecast)).isWithin(1e-9).of(ActivityCurve.FORECAST_MINUTES.toDouble())
        // a rate that falls by half over a minute counts as its mean over that minute
        assertThat(EffortAccounting.toCome(doubleArrayOf(60.0, 30.0))).isWithin(1e-9).of(0.75)
        assertThat(EffortAccounting.toCome(doubleArrayOf(60.0))).isEqualTo(0.0)
        assertThat(EffortAccounting.toCome(DoubleArray(0))).isEqualTo(0.0)
    }

    @Test
    fun theEffortGoesIntoTheActivityAndTheInsulinOnBoard() {
        // a steady 60 mg/dL an hour at an ISF of 50: 1 mg/dL a minute, 0.02 U a minute
        val withEffort = EffortAccounting.withEffort(iobArray(), steady(60.0), sens = 50.0)
        // the activity is read as -activity * sens * 5 per 5-minute step: 5 mg/dL a step
        assertThat(withEffort[0].activity * 50.0 * 5.0).isWithin(1e-9).of(5.0)
        // the insulin on board is all of the glucose still to come, over the ISF
        assertThat(withEffort[0].iob).isWithin(1e-9).of(ActivityCurve.FORECAST_MINUTES / 50.0)
        // and it falls by one step's worth at each step ahead
        for (i in 1 until withEffort.size) assertThat(withEffort[i - 1].iob - withEffort[i].iob).isWithin(1e-9).of(5.0 / 50.0)
        // the zero-temp projection takes the same: the effort does not depend on the insulin delivered
        assertThat(withEffort[0].iobWithZeroTemp!!.iob).isWithin(1e-9).of(withEffort[0].iob)
        assertThat(withEffort[0].iobWithZeroTemp!!.activity).isWithin(1e-9).of(withEffort[0].activity)
        // the insulin's own figures are added to, not replaced, and the array passed in is left as it was
        val own = iobArray(iob = 1.5, activity = 0.01)
        val added = EffortAccounting.withEffort(own, steady(60.0), sens = 50.0)
        assertThat(added[0].iob).isWithin(1e-9).of(1.5 + ActivityCurve.FORECAST_MINUTES / 50.0)
        assertThat(added[0].activity).isWithin(1e-9).of(0.01 + 1.0 / 50.0 / 60.0 * 60.0)
        assertThat(own[0].iob).isEqualTo(1.5)
        assertThat(own[0].activity).isEqualTo(0.01)
    }

    @Test
    fun theSameGlucoseComesBackWhateverTheIsf() {
        // dividing by the ISF on the way in and multiplying by it on the way out cancel: only the insulin changes
        val forecast = steady(60.0)
        for (sens in listOf(20.0, 50.0, 100.0)) {
            val withEffort = EffortAccounting.withEffort(iobArray(), forecast, sens)
            assertThat(withEffort[0].activity * sens * 5.0).isWithin(1e-9).of(5.0)             // mg/dL a step
            assertThat(withEffort[0].iob * sens).isWithin(1e-9).of(EffortAccounting.toCome(forecast))  // mg/dL
            assertThat(withEffort[0].iob).isWithin(1e-9).of(EffortAccounting.toCome(forecast) / sens)  // U
        }
    }

    @Test
    fun aFadingForecastRunsOutWithinTheArray() {
        // the stop-now forecast of a brisk walk the sensor has caught up with: 31 mg/dL to come, most of it in the
        // first half hour
        val walked = ActivityCurve.State(fast = 1.0, carry = 1.0, seen = 2.0)
        val forecast = ActivityCurve.effortForecast(walked, DoubleArray(4) { 1.0 }, 1.0, cgmLag = 8.0)
        val withEffort = EffortAccounting.withEffort(iobArray(), forecast, sens = 50.0)
        val toCome = EffortAccounting.toCome(forecast)
        assertThat(withEffort[0].iob).isWithin(1e-9).of(toCome / 50.0)
        assertThat(toCome).isWithin(0.01).of(31.21)
        // half an hour ahead little is left, and the activity is nearly gone too
        assertThat(withEffort[6].iob * 50.0).isLessThan(2.5)
        assertThat(withEffort[6].activity * 50.0 * 5.0).isLessThan(1.0)
        for (i in withEffort.indices) assertThat(withEffort[i].activity).isAtLeast(0.0)
    }

    @Test
    fun nothingIsAddedWithoutAnUptakeOrAUsableIsf() {
        val array = iobArray(iob = 1.0)
        assertThat(EffortAccounting.withEffort(array, DoubleArray(ActivityCurve.FORECAST_MINUTES + 1), 50.0)).isSameInstanceAs(array)
        assertThat(EffortAccounting.withEffort(array, steady(60.0), 0.0)).isSameInstanceAs(array)
        assertThat(EffortAccounting.withEffort(array, steady(60.0), -1.0)).isSameInstanceAs(array)
        assertThat(EffortAccounting.withEffort(array, steady(60.0), Double.POSITIVE_INFINITY)).isSameInstanceAs(array)
        assertThat(EffortAccounting.withEffort(emptyArray(), steady(60.0), 50.0)).isEmpty()
        // an entry with no zero-temp projection keeps none
        assertThat(EffortAccounting.withEffort(iobArray(zeroTemp = false), steady(60.0), 50.0)[0].iobWithZeroTemp).isNull()
    }
}
