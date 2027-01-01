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
 * Profile switch percentages, and a profile changed since, in the profile baseline of the Traffic Jam engine
 * ([TsunamiIobEngineImpl]). The pump delivers the rate in force then (ProfileFunction.getProfile), while the baseline
 * is the plain profile's rate, the one in force now without its percentage (ProfileFunction.getPlainProfile), so a
 * profile changed or switched to since counts exactly as a temp basal at the rate that ran. A percentage in force now
 * is the exception: over the whole period it runs the baseline is the rate it runs at, so it adds no insulin on board
 * while it runs, and the moment it is over every one of those minutes counts against the plain profile again, the past
 * included. The history browser asks without that exception (countThePercentageInForce false). A 1 U/h plain profile
 * unless said otherwise, a switch from 2 to 4 hours, a settled site, a CGM lag of 8 minutes and the defaults otherwise.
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
        apsAppliesSickDays: Boolean = true,
        plainRate: Double = 1.0
    ): List<TsunamiIobResult> {
        val multipliers = mock<ActivityMultiplierHistory>()
        whenever(multipliers.multiplierAt(any())).thenAnswer { invocation ->
            if (invocation.getArgument<Long>(0) in switchStart until switchEnd) multiplier else 1.0
        }
        val engine = engine(percentageAt, tempBasals, multipliers, Observable.never(), now, sickDays, apsAppliesSickDays, plainRate)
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
        apsAppliesSickDays: Boolean = true,
        plainRate: Double = 1.0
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
        // the switch records: the percentage in force at the time asked for, stamped at the minute that percentage started
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenAnswer { invocation ->
            val time = invocation.getArgument<Long>(0)
            val percentage = percentageAt(time)
            var from = time - time % minute
            while (from > start - 24 * hour && percentageAt(from - minute) == percentage) from -= minute
            profileRecord(percentage).copy(timestamp = from)
        }
        val profiles = HashMap<Int, Profile>()
        val profileFunction = mock<ProfileFunction>()
        whenever(profileFunction.getProfile(any<Long>())).thenAnswer { invocation ->
            percentageAt(invocation.getArgument(0)).let { percentage -> profiles.getOrPut(percentage) { profileAt(percentage) } }
        }
        // the plain profile: the one in force now, at 100%, which every minute's baseline is worked out from
        val plain = ProfileSealed.EPS(profileRecord(100).copy(basalBlocks = listOf(Block(24 * hour, plainRate))), null)
        whenever(profileFunction.getPlainProfile(any<Long>())).thenReturn(plain)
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
    private fun profileAt(percentage: Int): Profile = ProfileSealed.EPS(profileRecord(percentage), null)

    private fun profileRecord(percentage: Int): EPS = EPS(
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
    fun aProfileChangedSinceCountsThePastAgainstTheOneInForceNow() {
        // the pump ran 1 U/h all along; the profile in force now asks for less, so what it gave above that is on board
        val lowerNow = run({ 100 }, plainRate = 0.8)
        val asDelivered = run({ 100 })
        val higherNow = run({ 100 }, plainRate = 1.2)
        asDelivered.forEach { assertNoNetBasal(it) }
        // from the first hours on, not only from the change: the past is worked out again against today's profile
        for (i in pastTimes.indices.drop(12)) {
            assertThat(lowerNow[i].basalNetTotal.iob).isGreaterThan(0.0)
            assertThat(higherNow[i].basalNetTotal.iob).isLessThan(0.0)
            assertThat(lowerNow[i].basalNetTotal.iob).isGreaterThan(asDelivered[i].basalNetTotal.iob)
            assertThat(higherNow[i].basalNetTotal.iob).isLessThan(asDelivered[i].basalNetTotal.iob)
        }
        // and the baseline itself is the plain profile's, which is what the loop takes the delivered insulin off
        assertThat(lowerNow.last().profileBaselineTotal.iob).isLessThan(asDelivered.last().profileBaselineTotal.iob)
        assertThat(higherNow.last().profileBaselineTotal.iob).isGreaterThan(asDelivered.last().profileBaselineTotal.iob)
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
    fun whileAPercentageRunsItAddsNoNetBasalIob() {
        // Now is an hour into a 150% switch with no end set: the basal it adds is the need the percentage states, so
        // none of it is insulin on board - not the minutes it has run, not now, and not the minutes ahead, since the
        // pump goes on delivering that rate.
        val now = switchStart + hour
        val ahead = run({ time -> if (time >= switchStart) 150 else 100 }, now = now, times = (-12..24).map { now + it * 5 * minute })
        ahead.forEach { assertNoNetBasal(it) }
    }

    @Test
    fun onceABoostIsOverItCountsAsATempBasalAtItsRateFromItsFirstMinuteOn() {
        // The same switch, over by now: every minute of it counts against the plain profile again, the past included,
        // so it is that temp basal at every point in time.
        val boost = run(switchTo(150))
        val temp = run({ 100 }, tempOverTheSwitch(1.5))
        for (i in boost.indices) assertSameResults(boost[i], temp[i])
        // the insulin it added is on board, and of the 1 U it added, 0.65 U is left when it ended
        assertThat(boost[36].basalNetTotal.iob).isGreaterThan(0.0)
        assertThat(boost[48].basalNetTotal.iob).isWithin(0.005).of(0.65)
        assertThat(boost[60].basalNetTotal.iob).isWithin(0.005).of(0.31)
    }

    @Test
    fun aCutIsNegativeNetBasalIobOnlyOnceItIsOver() {
        val now = switchStart + hour
        run({ time -> if (time >= switchStart) 50 else 100 }, now = now, times = (-12..24).map { now + it * 5 * minute })
            .forEach { assertNoNetBasal(it) }
        val cut = run(switchTo(50))
        val temp = run({ 100 }, tempOverTheSwitch(0.5))
        for (i in cut.indices) assertSameResults(cut[i], temp[i])
        assertThat(cut[36].basalNetTotal.iob).isLessThan(0.0)
        assertThat(cut[48].basalNetTotal.iob).isWithin(0.005).of(-0.65)
    }

    @Test
    fun oneProfilePercentageAfterAnotherCountsAsOnePeriod() {
        // 150% from 2 to 4 hours and 130% from then on, an hour into the 130%: a percentage is still in force, so no
        // minute of the period is insulin on board, the 150% hours included.
        val chain = { time: Long -> if (time < switchStart) 100 else if (time < switchEnd) 150 else 130 }
        run(chain, now = switchEnd + hour).forEach { assertNoNetBasal(it) }
        // and back at 100% from 6 hours on: every minute of the period counts at the rate it ran, the 150% hours as
        // that temp basal and the 130% hours above it
        val over = run({ time -> if (time < switchStart) 100 else if (time < switchEnd) 150 else if (time < start + 6 * hour) 130 else 100 })
        val temp = run({ 100 }, tempOverTheSwitch(1.5))
        for (i in 0..47) assertSameResults(over[i], temp[i])
        for (i in 49..120) assertThat(over[i].basalNetTotal.iob).isGreaterThan(temp[i].basalNetTotal.iob)
    }

    @Test
    fun whenThePercentageGoesOffThePastIsWorkedOutAgainstTheProfilesOwnRate() {
        // A 150% switch has been running since 2 hours in, and it is now an hour after the first two of them. While it
        // runs, neither now nor an hour back holds any insulin on board of its own.
        var off = false
        val now = switchEnd + hour
        val historyChanged = PublishSubject.create<EventNewHistoryData>()
        val multipliers = mock<ActivityMultiplierHistory>()
        whenever(multipliers.multiplierAt(any())).thenReturn(1.0)
        val engine = engine({ time -> if (time >= switchStart && (!off || time < now)) 150 else 100 }, emptyList(), multipliers, historyChanged, now)
        assertNoNetBasal(engine.resultAt(switchEnd, 1.0))
        assertNoNetBasal(engine.resultAt(now, 1.0))

        // Switched off now, which marks the history changed: the hours it ran count against the profile's own rate
        // again, so the past reads as it would have without the switch - the 1 U its first two hours added leaves
        // 0.65 U on board at the end of them - and what is still acting is insulin on board now.
        off = true
        historyChanged.onNext(EventNewHistoryData(0, false))
        assertThat(engine.resultAt(switchEnd, 1.0).basalNetTotal.iob).isWithin(0.005).of(0.65)
        assertThat(engine.resultAt(now, 1.0).basalNetTotal.iob).isGreaterThan(0.65)
    }

    @Test
    fun theHistoryBrowserCountsAgainstTheProfilesOwnRateWhileAPercentageRuns() {
        // The same 150% switch running now, asked for as the history browser asks: every minute counts against the
        // plain profile, so what it shows is the same before and after the switch ends, while the running app's own
        // results hold no insulin on board from it until it is over.
        val now = switchStart + hour
        val times = (-12..12).map { now + it * 5 * minute }
        val multipliers = mock<ActivityMultiplierHistory>()
        whenever(multipliers.multiplierAt(any())).thenReturn(1.0)
        val engine = engine({ time -> if (time >= switchStart) 150 else 100 }, emptyList(), multipliers, Observable.never(), now)
        times.map { engine.resultAt(it, 1.0) }.forEach { assertNoNetBasal(it) }
        val browser = times.map { engine.resultAt(it, 1.0, countThePercentageInForce = false) }
        assertThat(browser.first().basalNetTotal.iob).isWithin(1e-9).of(0.0)
        assertThat(browser.last().basalNetTotal.iob).isGreaterThan(0.0)
    }

    @Test
    fun theActivityMultiplierAppliesToTheBaselineBothWays() {
        // The activity monitor had the loop multiply the basal by 0.8 over the 150% switch, and the pump delivered the
        // switch's 1.5 U/h. The baseline is the profile's own rate times the multiplier, 1 x 0.8 U/h, in force and
        // after, as with that temp basal under the same multiplier.
        val boost = run(switchTo(150), multiplier = 0.8)
        val tempUnderTheMultiplier = run({ 100 }, tempOverTheSwitch(1.5), multiplier = 0.8)
        for (i in boost.indices) assertSameResults(boost[i], tempUnderTheMultiplier[i])
        for (result in boost) assertSame(result.basalNetAutoTotal, result.basalNetTotal)
    }

    /** A 130% sick day over the switch's hours, unless said otherwise. */
    private val sickOverTheSwitch = SickDays(listOf(SickDays.SickDay(switchStart, switchEnd, 130)))

    @Test
    fun aSickDayCountsInTheBaselineWhileItRunsAndItsExtraIsIobOnceItHasEnded() {
        // The loop gives the sick day's 1.3 U/h as a temp basal on the 100% profile. While it runs that is the baseline:
        // no net basal insulin on board. A profile switch percentage no longer works this way -- it counts in the
        // baseline never, the sick day's factor while it runs.
        val sick = run({ 100 }, tempOverTheSwitch(1.3), sickDays = sickOverTheSwitch)
        for (i in 24..47) assertNoNetBasal(sick[i])
        // Once it has ended, the minutes it ran count at the profile's own rate: the extra it gave and is still on board
        // is insulin on board, as from that temp basal without a sick day.
        val temp = run({ 100 }, tempOverTheSwitch(1.3))
        for (i in 48..120) assertSameResults(sick[i], temp[i])
        assertThat(sick[60].basalNetTotal.iob).isGreaterThan(0.0)
    }

    @Test
    fun aProfileSwitchPercentageGoesOnTopOfASickDay() {
        // An 80% switch while the 130% sick day runs: the loop gives 0.8 x 1.3 = 1.04 U/h and the baseline is the sick
        // day's 1.3 U/h, since the switch's percentage never counts in it. What the switch withholds is negative insulin
        // on board, as a temp basal of 1.04 U/h under the sick day would be.
        val both = run(switchTo(80), tempOverTheSwitch(1.04), sickDays = sickOverTheSwitch)
        val temp = run({ 100 }, tempOverTheSwitch(1.04), sickDays = sickOverTheSwitch)
        for (i in both.indices) assertSameResults(both[i], temp[i])
        for (i in 25..47) assertThat(both[i].basalNetTotal.iob).isLessThan(0.0)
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
        // while the 130% runs, what the loop gave matches the baseline: no net basal
        for (i in 24..35) assertNoNetBasal(sick[i])
        // at 150%, the hour at 130% is measured against 1.5 U/h as well, so what it gave then falls short
        for (i in 36..47) assertThat(sick[i].basalNetTotal.iob).isLessThan(0.0)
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
            override fun addEarlier(runs: List<Pair<Long, Double>>) {}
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
