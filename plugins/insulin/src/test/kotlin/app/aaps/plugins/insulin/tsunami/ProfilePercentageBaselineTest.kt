package app.aaps.plugins.insulin.tsunami

import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.ActivityMultiplierHistory
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.TsunamiIobResult
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.rx.events.EventTherapyEventChange
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.math.abs

/**
 * The profile baseline of the Traffic Jam engine ([TsunamiIobEngineImpl]) is the profile's own basal rate, without the
 * profile switch's percentage. A percentage changes only the basal the pump delivers, so the insulin it adds or
 * withholds is net basal IOB, exactly as from a temp basal at that rate, while the switch runs and after it ends.
 * A 1 U/h profile, a switch from 2 to 4 hours, a settled site, a CGM lag of 8 minutes and the defaults otherwise;
 * every request is in the past.
 */
class ProfilePercentageBaselineTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val start = 1_700_000_000_000L / minute * minute
    private val switchStart = start + 2 * hour
    private val switchEnd = start + 4 * hour

    /** The engine's results every 5 minutes for 10 hours from [start]: index 24 is the switch's start, 48 its end. */
    private fun run(percentage: Int, tempBasals: List<TB> = emptyList(), multiplier: Double = 1.0): List<TsunamiIobResult> {
        val preferences = mock<Preferences>()
        whenever(preferences.get(DoubleKey.InsulinTrafficJamSpeedMultiplier)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamSiteStartSpeed)).thenReturn(0.31)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamSiteRamp)).thenReturn(48.0)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamMixing)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamCgmLag)).thenReturn(8.0)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamPulseSize)).thenReturn(0.05)
        whenever(preferences.get(DoubleKey.InsulinTrafficJamBolusSpeed)).thenReturn(1.5)
        whenever(preferences.get(DoubleKey.ApsAmaBolusSnoozeDivisor)).thenReturn(2.0)
        val persistenceLayer = mock<PersistenceLayer>()
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(Single.just(emptyList()))
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTimeToTime(any(), any(), any())).thenAnswer { invocation ->
            tempBasals.filter { it.timestamp in invocation.getArgument<Long>(0)..invocation.getArgument<Long>(1) }
        }
        whenever(persistenceLayer.getExtendedBolusesStartingFromTimeToTime(any(), any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), any<TE.Type>(), any())).thenReturn(emptyList())
        val plain = profileAt(100)
        val switched = profileAt(percentage)
        val profileFunction = mock<ProfileFunction>()
        whenever(profileFunction.getProfile(any<Long>())).thenAnswer { invocation ->
            if (invocation.getArgument<Long>(0) in switchStart until switchEnd) switched else plain
        }
        val dateUtil = mock<DateUtil>()
        whenever(dateUtil.now()).thenReturn(start + 10 * hour)
        val pump = mock<Pump>()
        whenever(pump.isFakingTempsByExtendedBoluses).thenReturn(false)
        val activePlugin = mock<ActivePlugin>()
        whenever(activePlugin.activePump).thenReturn(pump)
        val multipliers = mock<ActivityMultiplierHistory>()
        whenever(multipliers.multiplierAt(any())).thenAnswer { invocation ->
            if (invocation.getArgument<Long>(0) in switchStart until switchEnd) multiplier else 1.0
        }
        val rxBus = mock<RxBus>()
        whenever(rxBus.toObservable(EventNewHistoryData::class.java)).thenReturn(Observable.never())
        whenever(rxBus.toObservable(EventTherapyEventChange::class.java)).thenReturn(Observable.never())
        val engine = TsunamiIobEngineImpl(preferences, persistenceLayer, profileFunction, dateUtil, activePlugin, multipliers, rxBus)
        return (0..120).map { k -> engine.resultAt(start + k * 5 * minute, 1.0) }
    }

    /** A 1 U/h profile at [percentage]: its basal rate is the percentage of 1 U/h, as a profile switch's. */
    private fun profileAt(percentage: Int): Profile = mock<Profile>().also {
        whenever(it.percentage).thenReturn(percentage)
        whenever(it.getBasal(any<Long>())).thenReturn(percentage / 100.0)
    }

    /** A temp basal at [rate] U/h over the switch's hours, on the 100% profile. */
    private fun tempOverTheSwitch(rate: Double) =
        listOf(TB(timestamp = switchStart, type = TB.Type.NORMAL, isAbsolute = true, rate = rate, duration = switchEnd - switchStart))

    private fun assertSame(actual: IobTotal, expected: IobTotal) {
        assertThat(actual.iob).isWithin(1e-9).of(expected.iob)
        assertThat(actual.activity).isWithin(1e-12).of(expected.activity)
    }

    private fun assertSameRuns(actual: List<TsunamiIobResult>, expected: List<TsunamiIobResult>) {
        assertThat(actual.size).isEqualTo(expected.size)
        for (i in actual.indices) {
            assertSame(actual[i].basalNetTotal, expected[i].basalNetTotal)
            assertSame(actual[i].basalNetAutoTotal, expected[i].basalNetAutoTotal)
            assertSame(actual[i].profileBaselineTotal, expected[i].profileBaselineTotal)
        }
    }

    @Test
    fun atOneHundredPercentTheProfileBasalLeavesNoNetBasalIob() {
        for (result in run(100)) {
            assertThat(abs(result.basalNetTotal.iob)).isLessThan(1e-9)
            assertThat(abs(result.basalNetTotal.activity)).isLessThan(1e-12)
        }
    }

    @Test
    fun aBoostCountsLikeATempBasalAtItsRateWhileItRunsAndAfterItEnds() {
        val boost = run(150)
        assertSameRuns(boost, run(100, tempOverTheSwitch(1.5)))
        // The baseline is the 1 U/h profile throughout, so the switch's extra 0.5 U/h is insulin on board.
        val plain = run(100)
        for (i in boost.indices) assertSame(boost[i].profileBaselineTotal, plain[i].profileBaselineTotal)
        assertThat(boost[24].basalNetTotal.iob).isWithin(1e-9).of(0.0)
        // The README's figures: of the 1 U the switch adds, 0.65 U is on board when it ends and 0.31 U an hour later.
        assertThat(boost[36].basalNetTotal.iob).isWithin(0.005).of(0.43)
        assertThat(boost[48].basalNetTotal.iob).isWithin(0.005).of(0.65)
        assertThat(boost[60].basalNetTotal.iob).isWithin(0.005).of(0.31)
    }

    @Test
    fun aCutCountsTheInsulinItWithholds() {
        val cut = run(50)
        assertSameRuns(cut, run(100, tempOverTheSwitch(0.5)))
        assertThat(cut[48].basalNetTotal.iob).isWithin(0.005).of(-0.65)
    }

    @Test
    fun theActivityMultiplierAppliesToTheProfilesOwnRate() {
        // The loop delivered the profile switch's 1.5 U/h while the activity monitor had it multiply the basal by
        // 0.8: the baseline is 0.8 U/h, not 1.2, as with a temp basal of 1.5 U/h on the 100% profile.
        val boost = run(150, multiplier = 0.8)
        assertSameRuns(boost, run(100, tempOverTheSwitch(1.5), multiplier = 0.8))
        assertThat(boost[48].basalNetTotal.iob).isGreaterThan(run(150)[48].basalNetTotal.iob)
        for (result in boost) assertSame(result.basalNetAutoTotal, result.basalNetTotal)
    }
}
