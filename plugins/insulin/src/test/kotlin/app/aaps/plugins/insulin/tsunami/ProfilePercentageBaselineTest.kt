package app.aaps.plugins.insulin.tsunami

import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.ActivityMultiplierHistory
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.SickDays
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
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.profile.ProfileSealed
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.subjects.PublishSubject
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Profile switch percentages in the profile baseline of the Traffic Jam engine ([TsunamiIobEngineImpl]). While a
 * percentage is in force it counts in the baseline, so the insulin it adds or withholds is not insulin on board, in the
 * IOB and in the minutes ahead. Once another percentage is in force, the minutes of the ended one count at the
 * profile's own rate: the insulin it added and is still on board is IOB, the insulin it withheld negative IOB, exactly
 * as from a temp basal at its rate. A 1 U/h profile, a switch from 2 to 4 hours unless said otherwise, a settled site,
 * a CGM lag of 8 minutes and the defaults otherwise.
 */
class ProfilePercentageBaselineTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val start = 1_700_000_000_000L / minute * minute
    private val switchStart = start + 2 * hour
    private val switchEnd = start + 4 * hour

    /** Every 5 minutes for 10 hours from [start]: index 24 is the switch's start, 48 its end. */
    private val pastTimes = (0..120).map { start + it * 5 * minute }

    /** [percentage] from the switch's start to its end, 100% otherwise. */
    private fun switchTo(percentage: Int): (Long) -> Int = { time -> if (time in switchStart until switchEnd) percentage else 100 }

    /**
     * The engine's results at [times], with the profile at [percentageAt], [tempBasals], the activity monitor's
     * [multiplier] from the switch's start to its end, and [now].
     */
    private fun run(
        percentageAt: (Long) -> Int,
        tempBasals: List<TB> = emptyList(),
        multiplier: Double = 1.0,
        now: Long = start + 10 * hour,
        times: List<Long> = pastTimes,
        sickDays: SickDays = SickDays.NONE,
        apsAppliesSickDays: Boolean = true
    ): List<TsunamiIobResult> {
        val multipliers = mock<ActivityMultiplierHistory>()
        whenever(multipliers.multiplierAt(any())).thenAnswer { invocation ->
            if (invocation.getArgument<Long>(0) in switchStart until switchEnd) multiplier else 1.0
        }
        val engine = engine(percentageAt, tempBasals, multipliers, Observable.never(), now, sickDays, apsAppliesSickDays)
        return times.map { engine.resultAt(it, 1.0) }
    }

    /**
     * The engine with the profile at [percentageAt], [tempBasals], the activity monitor's record [multipliers], [now] and
     * [sickDays], which the APS applies if [apsAppliesSickDays], told of changes to the history by [historyChanged].
     */
    private fun engine(
        percentageAt: (Long) -> Int,
        tempBasals: List<TB>,
        multipliers: ActivityMultiplierHistory,
        historyChanged: Observable<EventNewHistoryData>,
        now: Long,
        sickDays: SickDays = SickDays.NONE,
        apsAppliesSickDays: Boolean = true
    ): TsunamiIobEngineImpl {
        val preferences = mock<Preferences>()
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn(sickDays.encode())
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
        val profiles = HashMap<Int, Profile>()
        val profileFunction = mock<ProfileFunction>()
        whenever(profileFunction.getProfile(any<Long>())).thenAnswer { invocation ->
            percentageAt(invocation.getArgument(0)).let { percentage -> profiles.getOrPut(percentage) { profileAt(percentage) } }
        }
        val dateUtil = mock<DateUtil>()
        whenever(dateUtil.now()).thenReturn(now)
        val pump = mock<Pump>()
        whenever(pump.isFakingTempsByExtendedBoluses).thenReturn(false)
        val activePlugin = mock<ActivePlugin>()
        whenever(activePlugin.activePump).thenReturn(pump)
        val aps = mock<APS>()
        whenever(aps.supportsSickDays()).thenReturn(apsAppliesSickDays)
        whenever(activePlugin.activeAPS).thenReturn(aps)
        val rxBus = mock<RxBus>()
        whenever(rxBus.toObservable(EventNewHistoryData::class.java)).thenReturn(historyChanged)
        whenever(rxBus.toObservable(EventTherapyEventChange::class.java)).thenReturn(Observable.never())
        return TsunamiIobEngineImpl(preferences, persistenceLayer, profileFunction, dateUtil, activePlugin, multipliers, rxBus)
    }

    /**
     * A 1 U/h profile at [percentage] as ProfileFunction.getProfile(time) returns it: the effective profile switch,
     * whose rate is already the percentage of 1 U/h and which keeps the percentage as its originalPercentage.
     */
    private fun profileAt(percentage: Int): Profile = ProfileSealed.EPS(
        EPS(
            timestamp = start,
            basalBlocks = listOf(Block(24 * hour, percentage / 100.0)),
            isfBlocks = listOf(Block(24 * hour, 50.0)),
            icBlocks = listOf(Block(24 * hour, 10.0)),
            targetBlocks = listOf(TargetBlock(24 * hour, 100.0, 100.0)),
            glucoseUnit = GlucoseUnit.MGDL,
            originalProfileName = "",
            originalCustomizedName = "",
            originalTimeshift = 0,
            originalPercentage = percentage,
            originalDuration = 0,
            originalEnd = 0,
            iCfg = ICfg("", 0, 0)
        ), null
    )

    /** A temp basal at [rate] U/h over the switch's hours, on the 100% profile. */
    private fun tempOverTheSwitch(rate: Double) =
        listOf(TB(timestamp = switchStart, type = TB.Type.NORMAL, isAbsolute = true, rate = rate, duration = switchEnd - switchStart))

    private fun assertSame(actual: IobTotal, expected: IobTotal) {
        assertThat(actual.iob).isWithin(1e-9).of(expected.iob)
        assertThat(actual.activity).isWithin(1e-12).of(expected.activity)
    }

    private fun assertSameResults(actual: TsunamiIobResult, expected: TsunamiIobResult) {
        assertSame(actual.basalNetTotal, expected.basalNetTotal)
        assertSame(actual.basalNetAutoTotal, expected.basalNetAutoTotal)
        assertSame(actual.profileBaselineTotal, expected.profileBaselineTotal)
    }

    private fun assertNoNetBasal(result: TsunamiIobResult) {
        assertThat(result.basalNetTotal.iob).isWithin(1e-9).of(0.0)
        assertThat(result.basalNetTotal.activity).isWithin(1e-12).of(0.0)
        assertThat(result.basalNetAutoTotal.iob).isWithin(1e-9).of(0.0)
    }

    @Test
    fun atOneHundredPercentTheProfileBasalLeavesNoNetBasalIob() {
        run({ 100 }).forEach { assertNoNetBasal(it) }
    }

    @Test
    fun anEffectiveProfileSwitchKeepsItsPercentageApartFromItsOwn() {
        // Its rate includes the percentage, and it reports 100%: the engine reads the percentage it was made with.
        val switched = profileAt(150)
        assertThat(switched.getBasal(switchStart)).isWithin(1e-12).of(1.5)
        assertThat(switched.percentage).isEqualTo(100)
    }

    @Test
    fun aBoostIsNotIobWhileItRunsAndItsExtraIsOnceItHasEnded() {
        val boost = run(switchTo(150))
        val temp = run({ 100 }, tempOverTheSwitch(1.5))
        for (i in 0..47) assertNoNetBasal(boost[i])
        for (i in 48..120) assertSameResults(boost[i], temp[i])
        // The README's figures: of the 1 U the switch added, 0.65 U is on board when it ends and 0.31 U an hour later.
        assertThat(boost[48].basalNetTotal.iob).isWithin(0.005).of(0.65)
        assertThat(boost[60].basalNetTotal.iob).isWithin(0.005).of(0.31)
    }

    @Test
    fun aCutIsNotIobWhileItRunsAndWhatItWithheldIsNegativeIobOnceItHasEnded() {
        val cut = run(switchTo(50))
        val temp = run({ 100 }, tempOverTheSwitch(0.5))
        for (i in 0..47) assertNoNetBasal(cut[i])
        for (i in 48..120) assertSameResults(cut[i], temp[i])
        assertThat(cut[48].basalNetTotal.iob).isWithin(0.005).of(-0.65)
    }

    @Test
    fun theForecastDoesNotCountThePercentageInForce() {
        // Now is an hour into a 150% switch with no end set: neither the insulin it added so far nor the insulin it
        // will add in the next 2 hours is insulin on board.
        val now = switchStart + hour
        run({ time -> if (time >= switchStart) 150 else 100 }, now = now, times = (-12..24).map { now + it * 5 * minute })
            .forEach { assertNoNetBasal(it) }
    }

    @Test
    fun aPercentageHasEndedOnceAnotherIsInForce() {
        // 150% from 2 to 4 hours, then 130% with no end: from 4 hours on, the 150% counts as a temp basal at its rate,
        // the 130% in force not at all.
        val switches = run({ time -> if (time < switchStart) 100 else if (time < switchEnd) 150 else 130 })
        val temp = run({ 100 }, tempOverTheSwitch(1.5))
        for (i in 0..47) assertNoNetBasal(switches[i])
        for (i in 48..120) {
            assertSame(switches[i].basalNetTotal, temp[i].basalNetTotal)
            assertSame(switches[i].basalNetAutoTotal, temp[i].basalNetAutoTotal)
        }
    }

    @Test
    fun theActivityMultiplierAppliesToTheBaselineBothWays() {
        // The activity monitor had the loop multiply the basal by 0.8 over the 150% switch, and the pump delivered the
        // switch's 1.5 U/h. While the switch is in force the baseline is 1.5 x 0.8 = 1.2 U/h: 0.3 U/h on board, 0.6 of
        // what a temp basal of 1.5 U/h on the 100% profile leaves. Once it has ended, the baseline is 1 x 0.8 U/h, as
        // with that temp basal under the same multiplier.
        val boost = run(switchTo(150), multiplier = 0.8)
        val temp = run({ 100 }, tempOverTheSwitch(1.5))
        for (i in 25..47) assertThat(boost[i].basalNetTotal.iob).isWithin(1e-9).of(0.6 * temp[i].basalNetTotal.iob)
        val tempUnderTheMultiplier = run({ 100 }, tempOverTheSwitch(1.5), multiplier = 0.8)
        for (i in 48..120) assertSameResults(boost[i], tempUnderTheMultiplier[i])
        for (result in boost) assertSame(result.basalNetAutoTotal, result.basalNetTotal)
    }

    /** A 130% sick day over the switch's hours, unless said otherwise. */
    private val sickOverTheSwitch = SickDays(listOf(SickDays.SickDay(switchStart, switchEnd, 130)))

    @Test
    fun aSickDayCountsInTheBaselineWhileItRunsAndItsExtraIsIobOnceItHasEnded() {
        // The loop gives the sick day's 1.3 U/h as a temp basal on the 100% profile. While it runs that is the baseline,
        // as for a 130% profile switch the pump delivers: no net basal insulin on board.
        val sick = run({ 100 }, tempOverTheSwitch(1.3), sickDays = sickOverTheSwitch)
        val boost = run(switchTo(130))
        for (i in 24..47) {
            assertNoNetBasal(sick[i])
            assertSameResults(sick[i], boost[i])
        }
        // Once it has ended, the minutes it ran count at the profile's own rate: the extra it gave and is still on board
        // is insulin on board, as from that temp basal without a sick day, and as once the switch has ended.
        val temp = run({ 100 }, tempOverTheSwitch(1.3))
        for (i in 48..120) {
            assertSameResults(sick[i], temp[i])
            assertSameResults(sick[i], boost[i])
        }
        assertThat(sick[60].basalNetTotal.iob).isGreaterThan(0.0)
    }

    @Test
    fun aProfileSwitchPercentageGoesOnTopOfASickDay() {
        // An 80% switch while the 130% sick day runs: the loop gives 0.8 x 1.3 = 1.04 U/h, the baseline then
        val both = run(switchTo(80), tempOverTheSwitch(1.04), sickDays = sickOverTheSwitch)
        for (i in 24..47) assertNoNetBasal(both[i])
    }

    @Test
    fun sickDaysThatFollowEachOtherCountAtTheFactorInForceOverTheWholePeriod() {
        // 130% for the first hour, then 150%, started again with no time between: one sick period. The loop gave 1.3
        // and then 1.5 U/h. At 150%, the hour at 130% counts at 1.5 U/h too, as under a 150% switch over both hours:
        // what it gave then falls short of what is needed now.
        val oneHour = switchStart + hour
        val days = SickDays(listOf(SickDays.SickDay(switchStart, oneHour, 130), SickDays.SickDay(oneHour, switchEnd, 150)))
        val temps = listOf(
            TB(timestamp = switchStart, type = TB.Type.NORMAL, isAbsolute = true, rate = 1.3, duration = hour),
            TB(timestamp = oneHour, type = TB.Type.NORMAL, isAbsolute = true, rate = 1.5, duration = hour)
        )
        val sick = run({ 100 }, temps, sickDays = days)
        val at130 = run(switchTo(130), temps)
        val at150 = run(switchTo(150), temps)
        for (i in 24..35) assertSameResults(sick[i], at130[i])
        for (i in 36..47) assertSameResults(sick[i], at150[i])
        assertThat(sick[40].basalNetTotal.iob).isLessThan(0.0)
    }

    @Test
    fun aSickDayCountsOnlyWithAnApsThatAppliesIt() {
        val ignored = run({ 100 }, tempOverTheSwitch(1.3), sickDays = sickOverTheSwitch, apsAppliesSickDays = false)
        val temp = run({ 100 }, tempOverTheSwitch(1.3))
        for (i in ignored.indices) assertSameResults(ignored[i], temp[i])
    }

    @Test
    fun aSickDayMovedBackCountsTheBasalGivenSinceAgainstTheHigherNeed() {
        // 1 U/h delivered as is all along. Switched on at 130% just now, the basal before it counts at the profile's
        // rate: nothing on board. Moved back, the basal given since counts against 1.3 U/h, and the part of it still
        // acting shows as missing (the README's figures): about half a unit, the most from about 7 hours back.
        val ref = start + 20 * hour
        fun sinceHoursBack(h: Int): Double {
            val days = SickDays(listOf(SickDays.SickDay(ref - h * hour, SickDays.OPEN_END, 130)))
            return run({ 100 }, now = ref + hour, times = listOf(ref), sickDays = days).single().basalNetTotal.iob
        }
        assertThat(sinceHoursBack(0)).isWithin(1e-9).of(0.0)
        assertThat(sinceHoursBack(2)).isWithin(0.005).of(-0.39)
        assertThat(sinceHoursBack(4)).isWithin(0.005).of(-0.47)
        assertThat(sinceHoursBack(7)).isWithin(0.005).of(-0.49)
        assertThat(sinceHoursBack(12)).isWithin(0.005).of(-0.49)
    }

    @Test
    fun aReworkedActivityRecordCountsOnceTheHistoryIsMarkedChanged() {
        // The activity monitor's record says 0.8 over the switch's hours on the 100% profile, delivered as is. A change
        // to a weight of the activity curve or its floor works the record out again, here to 0.6
        // (ActivityMultiplierHistory.replace), and marks the history changed (EventNewHistoryData).
        var recorded = 0.8
        val multipliers = object : ActivityMultiplierHistory {
            override fun record(time: Long, multiplier: Double) {}
            override fun multiplierAt(time: Long): Double = if (time in switchStart until switchEnd) recorded else 1.0
            override fun replace(runs: List<Pair<Long, Double>>) {}
        }
        val historyChanged = PublishSubject.create<EventNewHistoryData>()
        val engine = engine({ 100 }, emptyList(), multipliers, historyChanged, start + 10 * hour)
        val at = switchEnd + hour
        val before = engine.resultAt(at, 1.0)
        recorded = 0.6
        assertSameResults(engine.resultAt(at, 1.0), before)  // until then the engine keeps the results it worked out
        historyChanged.onNext(EventNewHistoryData(switchStart, false))
        // then they are the new record's: the profile basal delivered over a lower baseline, more of it on board
        val after = engine.resultAt(at, 1.0)
        assertSameResults(after, run({ 100 }, multiplier = 0.6, times = listOf(at)).single())
        assertThat(after.basalNetTotal.iob).isGreaterThan(before.basalNetTotal.iob)
        assertThat(before.basalNetTotal.iob).isGreaterThan(0.0)
    }
}
