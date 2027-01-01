package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurve.State
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

class ActivityCurveTest {

    /**
     * Runs the curve a minute at a time over [steps] (steps in minute 1, 2, ...), as a loop running every minute would,
     * with a workout marked by hand over the minutes [workout] at [workoutIntensity].
     */
    private fun run(
        steps: List<Int>, start: State = State(), workout: LongRange = LongRange.EMPTY, workoutIntensity: Double = 0.0,
        cgmLag: Double = LAG
    ): List<State> {
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val out = mutableListOf<State>()
        var last = 0L
        var state = start
        for (m in 1L..steps.size) {
            val (l, s) =
                ActivityCurve.advance(
                    last, state, m + 1, minutes.filter { it.first > ActivityCurve.neededAfter(last) && it.first <= m }, cgmLag,
                    workout, workoutIntensity
                )
            last = l
            state = s
            out.add(s)
        }
        return out
    }

    /** The CGM lag the tests work at: the setting's own default (DoubleKey.InsulinTrafficJamCgmLag). */
    private val LAG = 8.0

    private fun ratio(state: State) = ActivityCurve.ratio(state, 1.0)
    private fun uptake(state: State) = ActivityCurve.effortUptake(state, 1.0)
    private fun seen(state: State) = ActivityCurve.effortSeen(state, 1.0)
    private fun minutes(steps: Int, n: Int) = List(n) { steps }

    @Test
    fun intensityFollowsTheCadenceAnchors() {
        assertThat(ActivityCurve.intensity(30.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.intensity(40.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.intensity(70.0)).isWithin(1e-12).of(0.2)
        assertThat(ActivityCurve.intensity(100.0)).isWithin(1e-12).of(0.4)  // about 3 METs
        assertThat(ActivityCurve.intensity(130.0)).isWithin(1e-12).of(1.0)  // about 6 METs
        assertThat(ActivityCurve.intensity(160.0)).isWithin(1e-12).of(1.6)
        assertThat(ActivityCurve.intensity(250.0)).isEqualTo(2.0)
        assertThat(ActivityCurve.intensity(Double.NaN)).isEqualTo(0.0)
    }

    @Test
    fun aBriskWalkTakesUpGlucoseWhileItLastsAndLeavesLittleBehind() {
        // 30 minutes at 110 steps/min, then rest: the muscle's uptake ends with the walk, within half an hour
        val s = run(minutes(110, 30) + minutes(0, 480))
        assertThat(uptake(s[29])).isWithin(0.01).of(63.85)                        // mg/dL an hour, at its end
        assertThat(uptake(s[59]) / uptake(s[29])).isWithin(0.002).of(0.032)        // 30 minutes after
        // the basal ratio takes the recovery part alone: as the ISF's, the floor far below
        assertThat(listOf(29, 59, 89, 149, 269, 509).map { ratio(s[it]) }).containsExactly(0.97, 0.97, 0.97, 0.97, 0.98, 1.0).inOrder()
    }

    @Test
    fun aFortyFiveMinuteRunTakesAboutSevenPercentOffTheNightAfter() {
        val s = run(minutes(160, 45) + minutes(0, 24 * 60))
        val night = (45 + 240 until 45 + 720)                           // 4 to 12 hours after
        val nextDay = (45 + 960 until 45 + 1440)                        // 16 to 24 hours after
        assertThat(night.map { ratio(s[it]) }.average()).isWithin(0.015).of(0.93)
        assertThat(nextDay.map { ratio(s[it]) }.average()).isWithin(0.015).of(0.98)
        // at recovery weight 5, the size of the clamp studies, about a quarter
        val clamp = { i: Int -> ActivityCurve.ratio(s[i], 5.0) }
        assertThat(night.map(clamp).average()).isWithin(0.015).of(0.73)
        assertThat(nextDay.map(clamp).average()).isWithin(0.015).of(0.91)
    }

    @Test
    fun theRecoveryFallsAtALimitedPaceAndEnds() {
        // 45 minutes at 130 steps/min (intensity 1), then a day of rest: the late pool falls by about the same amount
        // every hour, 1 / 44 of its capacity, slowing only near empty, and then it is gone
        val s = run(minutes(130, 45) + minutes(0, 24 * 60))
        for (hour in listOf(2, 8, 12)) assertThat(s[44 + 60 * hour].late - s[44 + 60 * (hour + 1)].late).isWithin(0.003).of(60.0 / ActivityCurve.LATE_CLEAR_MINUTES)
        val end = s[44].late
        for ((hours, left) in listOf(3 to 0.86, 8 to 0.56, 11 to 0.39, 17 to 0.06))
            assertThat(s[44 + 60 * hours].late / end).isWithin(0.01).of(left)
        assertThat(s[44 + 20 * 60].late).isLessThan(0.001)
        // the bigger the session, the longer it lasts: a 30-minute brisk walk is gone within 10 hours, 2 hours at
        // intensity 1 last more than 30
        fun hoursToGo(session: List<Int>): Double {
            val r = run(session + minutes(0, 48 * 60))
            return ((session.size until r.size).first { r[it].late < 0.001 } - session.size + 1) / 60.0
        }
        assertThat(hoursToGo(minutes(110, 30))).isLessThan(10.0)
        assertThat(hoursToGo(minutes(130, 120))).isGreaterThan(30.0)
    }

    @Test
    fun restingIsSteppingWithNoWork() {
        // the rest worked out at once and the minutes stepped one by one agree, over a minute as over a day
        for (late in listOf(0.9, 0.39, 0.05, 0.004)) {
            val start = State(fast = 0.3, carry = 0.4, late = late, adrenaline = 0.5)
            for (n in listOf(1, 60, 600, 1440)) {
                var stepped = start
                repeat(n) { stepped = ActivityCurve.step(stepped, 0.0, cgmLag = LAG) }
                val rested = ActivityCurve.rest(start, n.toLong(), LAG)
                assertThat(stepped.late).isWithin(1e-9).of(rested.late)
                assertThat(stepped.fast).isWithin(1e-12).of(rested.fast)
                assertThat(stepped.carry).isWithin(1e-12).of(rested.carry)
                assertThat(stepped.adrenaline).isWithin(1e-12).of(rested.adrenaline)
            }
        }
        // an empty pool stays empty, and a long rest empties a full one without going below 0
        assertThat(ActivityCurve.rest(State(), 600, LAG).late).isEqualTo(0.0)
        assertThat(ActivityCurve.rest(State(late = 0.98), 1_000_000, LAG).late).isEqualTo(0.0)
    }

    @Test
    fun everyMinuteAboveFortyStepsCountsSpreadOverFiveMinutes() {
        // a single minute at a walking pace counts (Tudor-Locke's minute bands), a fifth of it in each of 5 minutes
        val kitchen = run(listOf(90, 0, 0, 0, 0, 0, 0))
        var expected = State()
        for (i in 0 until ActivityCurve.SMOOTHING_MINUTES) {
            expected = ActivityCurve.step(expected, ActivityCurve.intensity(90.0) / ActivityCurve.SMOOTHING_MINUTES, cgmLag = LAG)
            assertThat(kitchen[i].fast).isWithin(1e-12).of(expected.fast)
            assertThat(kitchen[i].carry).isWithin(1e-12).of(expected.carry)
            assertThat(kitchen[i].late).isWithin(1e-12).of(expected.late)
        }
        assertThat(kitchen[5]).isEqualTo(ActivityCurve.rest(kitchen[4], 1, LAG))
        // the uptake builds over the 5 minutes and then fades, mg/dL an hour; too little recovery to move a ratio
        val expectedUptake = listOf(1.014, 1.873, 2.605, 3.228, 3.760, 3.203, 2.735)
        for (i in kitchen.indices) assertThat(uptake(kitchen[i])).isWithin(0.001).of(expectedUptake[i])
        for (k in kitchen) assertThat(ratio(k)).isEqualTo(1.0)
        // 40 steps or fewer in a minute count nothing
        for (s in run(listOf(40, 30, 10, 0, 0, 0, 0))) assertThat(s).isEqualTo(State())
    }

    @Test
    fun stopAndGoCountsItsFastMinutesAtTheirPace() {
        // 2 minutes at 120 and 3 still, for half an hour, against the same steps spread evenly (48 a minute)
        val stopAndGo = run(List(6) { listOf(120, 120, 0, 0, 0) }.flatten()).last()
        val even = run(minutes(48, 30)).last()
        assertThat(stopAndGo.late).isGreaterThan(5 * even.late)
        assertThat(ratio(stopAndGo)).isLessThan(ratio(even))
        // a slow minute inside a walk counts nothing of its own
        assertThat(run(listOf(110, 110, 110, 30, 110, 0))).isEqualTo(run(listOf(110, 110, 110, 0, 110, 0)))
    }

    @Test
    fun stopAndGoMovesTheUptakeSmoothly() {
        // errands: 2 minutes at 100 steps/min, a slow one and 2 still, 8 times: the uptake only goes up while they last,
        // where each minute straight in would drop back in every pause
        val errands = run(minutes(0, 10) + List(8) { listOf(100, 100, 30, 0, 0) }.flatten() + minutes(0, 30)).map { uptake(it) }
        for (i in 11 until 50) assertThat(errands[i]).isAtLeast(errands[i - 1])
        assertThat(errands[49]).isWithin(0.05).of(17.4)
    }

    @Test
    fun separateSessionsAdd() {
        val sprint = listOf(140, 140, 140, 140, 140, 140, 140, 140, 140, 140, 200, 100, 200, 100, 200, 100, 200, 100, 110, 100)
        val gap = minutes(0, 60)
        val walk = minutes(100, 30)
        val tail = minutes(0, 180)
        val both = run(sprint + gap + walk + tail)
        val sprintOnly = run(sprint + gap + minutes(0, walk.size) + tail)
        val walkOnly = run(minutes(0, sprint.size) + gap + walk + tail)
        for (i in both.indices) {
            // the fast and carry-over parts add exactly, whatever came before
            assertThat(both[i].fast).isWithin(1e-12).of(sprintOnly[i].fast + walkOnly[i].fast)
            assertThat(both[i].carry).isWithin(1e-12).of(sprintOnly[i].carry + walkOnly[i].carry)
            // the late pool, one pool, never holds less than either alone: while the walk fills it, less than the sum
            // (saturation), and later more, as the fuller pool takes longer to empty at its limited pace
            if (i < 110) assertThat(both[i].late).isAtMost(sprintOnly[i].late + walkOnly[i].late + 1e-12)
            assertThat(both[i].late).isAtLeast(maxOf(sprintOnly[i].late, walkOnly[i].late))
            // so a walk after a sprint can only lower the ratio further, and the uptakes add
            assertThat(ratio(both[i])).isAtMost(minOf(ratio(sprintOnly[i]), ratio(walkOnly[i])))
            assertThat(uptake(both[i])).isWithin(1e-9).of(uptake(sprintOnly[i]) + uptake(walkOnly[i]))
        }
        assertThat(both.indices.maxOf { both[it].late - sprintOnly[it].late - walkOnly[it].late }).isGreaterThan(0.0)
    }

    @Test
    fun sessionsHoursApartNeverLeaveLessThanEitherAlone() {
        // 45 minutes at 130 steps/min, and again 6 hours later: at every minute the two leave at least as much as either
        // alone, and the ISF ratio is never higher; the merged pool lasts longer than both alone added up
        val session = minutes(130, 45)
        val gap = minutes(0, 6 * 60)
        val after = minutes(0, 24 * 60)
        val both = run(session + gap + session + after)
        val first = run(session + gap + minutes(0, 45) + after)
        val second = run(minutes(0, 45) + gap + session + after)
        for (i in both.indices) {
            assertThat(both[i].late).isAtLeast(maxOf(first[i].late, second[i].late))
            assertThat(ActivityCurve.ratio(both[i], 1.0)).isAtMost(minOf(ActivityCurve.ratio(first[i], 1.0), ActivityCurve.ratio(second[i], 1.0)))
        }
        assertThat(both.indices.maxOf { both[it].late - first[it].late - second[it].late }).isWithin(0.01).of(0.14)
    }

    @Test
    fun aShortStopDoesNotStrengthenAWalk() {
        // the same hour of walking, ending at the same time, with and without a 5-minute stop in it
        val continuous = run(minutes(0, 5) + minutes(100, 60) + minutes(0, 55)).last()
        val stopped = run(minutes(100, 30) + minutes(0, 5) + minutes(100, 30) + minutes(0, 55)).last()
        assertThat(ratio(stopped)).isAtLeast(ratio(continuous))
        assertThat(stopped.late).isAtMost(continuous.late)
    }

    @Test
    fun theLatePartSaturates() {
        val s = run(minutes(130, 12 * 60)).last()  // 12 hours at 130 steps/min, intensity 1
        // where the work's fill, (1 - late) / LATE_DOSE_MINUTES, meets the limited pace, late / (K + late) / LATE_CLEAR_MINUTES
        val a = 1.0 / ActivityCurve.LATE_DOSE_MINUTES
        val b = 1.0 / ActivityCurve.LATE_CLEAR_MINUTES - a * (1.0 - ActivityCurve.LATE_HALF_PACE)
        val steady = (-b + sqrt(b * b + 4.0 * a * a * ActivityCurve.LATE_HALF_PACE)) / (2.0 * a)
        assertThat(s.late).isWithin(1e-3).of(steady)
        assertThat(s.late).isLessThan(1.0)
    }

    @Test
    fun theRecoveryWeightShapesTheRatio() {
        // the effort is no part of the ratio, whatever its weight
        val fastOnly = State(fast = 0.15, carry = 0.05)
        assertThat(ActivityCurve.ratio(fastOnly, 1.0)).isEqualTo(1.0)
        val lateOnly = State(late = 0.5)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0)).isWithin(1e-12).of(0.91)
        assertThat(ActivityCurve.ratio(lateOnly, 2.0)).isWithin(1e-12).of(0.83)
        assertThat(ActivityCurve.ratio(lateOnly, 5.0)).isWithin(1e-12).of(0.67)
        assertThat(ActivityCurve.ratio(lateOnly, 0.0)).isEqualTo(1.0)
        // the last traces of the late pool count as no activity
        assertThat(ActivityCurve.ratio(State(late = 0.004), 1.0)).isEqualTo(1.0)
    }

    @Test
    fun theMusclesUptakeIsGlucoseWhateverTheBasalRate() {
        val walking = State(fast = 0.1, carry = 0.1)   // 11 mg/dL an hour of uptake at weight 1
        assertThat(ActivityCurve.effortUptake(walking, 1.0)).isWithin(1e-12).of(11.0)
        assertThat(ActivityCurve.effortUptake(walking, 0.5)).isWithin(1e-12).of(5.5)
        assertThat(ActivityCurve.effortUptake(walking, 2.0)).isWithin(1e-12).of(22.0)
        assertThat(ActivityCurve.effortUptake(walking, 0.0)).isEqualTo(0.0)
        // the share the liver makes up for in a hard workout is taken off; the late pool takes no part
        assertThat(ActivityCurve.effortUptake(walking.copy(adrenaline = 0.5), 1.0)).isWithin(1e-12).of(5.5)
        assertThat(ActivityCurve.effortUptake(walking.copy(adrenaline = 1.0), 1.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.effortUptake(State(late = 0.5), 1.0)).isEqualTo(0.0)
    }

    @Test
    fun advancingInOneGoEqualsAdvancingEveryMinute() {
        val steps = minutes(0, 3) + listOf(60, 120, 120, 30, 0, 110, 150, 150, 0, 0, 0, 0, 0, 0, 90, 90, 90, 90) + minutes(0, 40)
        val everyMinute = run(steps).last()
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val (last, inOneGo) = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG)
        assertThat(last).isEqualTo(steps.size.toLong())
        assertThat(inOneGo.fast).isWithin(1e-12).of(everyMinute.fast)
        assertThat(inOneGo.carry).isWithin(1e-12).of(everyMinute.carry)
        assertThat(inOneGo.late).isWithin(1e-12).of(everyMinute.late)
    }

    @Test
    fun advanceCountsMissingMinutesAsRestAndNoMinuteTwice() {
        val start = State(fast = 0.3, carry = 0.4, late = 0.2)
        // nothing new: the minute before the current one is already counted
        assertThat(ActivityCurve.advance(100, start, 101, emptyList(), LAG)).isEqualTo(100L to start)
        // no steps for 60 minutes: rest
        val (last, rested) = ActivityCurve.advance(100, start, 161, emptyList(), LAG)
        assertThat(last).isEqualTo(160L)
        assertThat(rested.late).isWithin(1e-12).of(ActivityCurve.rest(start, 60, LAG).late)
        // minutes already counted are not counted again, but take part in the averages of the minutes after them; the
        // current minute is left out: minute 101 averages minutes 97 to 101 and minute 102 minutes 98 to 102, 3 of them
        // with steps each
        val u = ActivityCurve.intensity(150.0) / ActivityCurve.SMOOTHING_MINUTES
        val (last2, s2) = ActivityCurve.advance(100, start, 103, listOf(95L to 150, 99L to 150, 100L to 150, 101L to 150, 103L to 150), LAG)
        val expected = ActivityCurve.step(ActivityCurve.step(start, 3 * u, cgmLag = LAG), 3 * u, cgmLag = LAG)
        assertThat(last2).isEqualTo(102L)
        assertThat(s2.fast).isWithin(1e-12).of(expected.fast)
        assertThat(s2.carry).isWithin(1e-12).of(expected.carry)
        assertThat(s2.late).isWithin(1e-12).of(expected.late)
    }

    @Test
    fun theRatioTakesTheLatePartOnly() {
        // the floor holds, beyond the weight's own range too
        assertThat(ActivityCurve.ratio(State(late = 0.9), 10.0)).isEqualTo(ActivityCurve.RATIO_FLOOR)
        assertThat(ActivityCurve.ratio(State(fast = 1.0, carry = 0.5, late = 0.5), 1.0)).isWithin(1e-12).of(0.91)
        // a brisk 30-minute walk: the basal rate, the ISF and iobTH take the same recovery part, while the effort is
        // counted as insulin activity apart
        val s = run(minutes(110, 30) + minutes(0, 480))
        assertThat(listOf(29, 59, 149, 509).map { ratio(s[it]) }).containsExactly(0.97, 0.97, 0.97, 1.0).inOrder()
        assertThat(uptake(s[29])).isGreaterThan(60.0)
        assertThat(uptake(s[509])).isLessThan(1e-9)
    }

    @Test
    fun theFloorSettingBoundsTheBasalRatioAloneAndTheIsfRatioHasALimitOfItsOwn() {
        // the end of a brisk 30-minute walk: the recovery part 0.97
        val walked = run(minutes(110, 30) + minutes(0, 10))[29]
        assertThat(ActivityCurve.ratio(walked, 1.0)).isEqualTo(0.97)
        // the late pool saturates below 1: after a day at the top intensity the ISF ratio is 0.84 at recovery weight 1 and
        // 0.72 at 2; at the top of the weight's range, 5, the recovery part is just above the ISF ratio's limit, which it
        // reaches rounded
        val endless = run(minutes(180, 24 * 60)).last()
        assertThat(ActivityCurve.ratio(endless, 1.0)).isEqualTo(0.84)
        assertThat(ActivityCurve.ratio(endless, 2.0)).isEqualTo(0.72)
        assertThat(ActivityCurve.recoveryPart(endless, 5.0)).isGreaterThan(ActivityCurve.RATIO_FLOOR)
        assertThat(ActivityCurve.ratio(endless, 5.0)).isEqualTo(ActivityCurve.RATIO_FLOOR)
    }

    @Test
    fun theMonitorSetsTheCurvesRatioWhileItIsBelowOneOrTheBodyIsMovingAndItsOwnOtherwise() {
        val settings = ActivityCurve.Settings(1.0, 1.0)
        // the end of a brisk 30-minute walk: the recovery part, 0.97, for the basal rate, the ISF and iobTH alike
        val walked = run(minutes(110, 30) + minutes(0, 10))[29]
        // the curve's, whatever the monitor sets without it
        assertThat(ActivityCurve.applied(walked, 1.3, settings)).isEqualTo(0.97)
        assertThat(ActivityCurve.applied(walked, 1.0, settings)).isEqualTo(0.97)
        // the first minutes of a walk, before the recovery shows in a ratio: the curve's 1, not inactivity's
        val starting = State(fast = 0.2, carry = 0.1)
        assertThat(ActivityCurve.ratio(starting, 1.0)).isEqualTo(1.0)
        assertThat(ActivityCurve.applied(starting, 1.3, settings)).isEqualTo(1.0)
        // the last traces of an uptake count as none
        assertThat(ActivityCurve.applied(State(carry = 0.005), 1.3, settings)).isEqualTo(1.3)
        assertThat(ActivityCurve.moving(State(carry = ActivityCurve.MOVING_POOLS))).isTrue()
        assertThat(ActivityCurve.moving(State(carry = ActivityCurve.MOVING_POOLS, adrenaline = 0.5))).isFalse()
        // with both weights at 0 the curve asks for nothing, but a moving body is still not an inactive one: 1, not
        // inactivity's raised ratio. The movement test reads the pools, which no weight scales.
        assertThat(ActivityCurve.applied(walked, 1.3, ActivityCurve.Settings(0.0, 0.0))).isEqualTo(1.0)
        assertThat(ActivityCurve.moving(walked)).isTrue()
        // no activity at all: the monitor's own ratio, inactivity's or 1
        assertThat(ActivityCurve.moving(State())).isFalse()
        assertThat(ActivityCurve.applied(State(), 1.15, settings)).isEqualTo(1.15)
        assertThat(ActivityCurve.applied(State(), 1.0, settings)).isEqualTo(1.0)
        // a monitor that sets none, switched off or overridden by a temp target: 1, and no uptake counted
        assertThat(ActivityCurve.applied(walked, null, settings)).isEqualTo(1.0)
        assertThat(ActivityCurve.appliedEffort(walked, null, settings)).isEqualTo(0.0)
        // what is counted is what the CGM shows, which lags the uptake in blood the movement test reads
        assertThat(ActivityCurve.appliedEffort(walked, 1.0, settings)).isWithin(1e-12).of(seen(walked))
        assertThat(seen(walked)).isLessThan(uptake(walked))
        // the settings are held to their ranges
        assertThat(ActivityCurve.Settings(3.0, 7.0).limited()).isEqualTo(ActivityCurve.Settings(2.0, 5.0))
        assertThat(ActivityCurve.Settings(-1.0, -1.0).limited()).isEqualTo(ActivityCurve.Settings(0.0, 0.0))
    }

    @Test
    fun aWorkoutMarkedByHandCountsAsStepsAtItsIntensityWould() {
        // 45 minutes marked at intensity 1 with no steps, against 45 minutes at 130 steps/min, which is intensity 1
        val walked = run(minutes(130, 45) + minutes(0, 300))
        val marked = run(minutes(0, 345), workout = 1L..45L, workoutIntensity = 1.0)
        for (i in walked.indices) {
            assertThat(marked[i].fast).isWithin(1e-12).of(walked[i].fast)
            assertThat(marked[i].carry).isWithin(1e-12).of(walked[i].carry)
            assertThat(marked[i].late).isWithin(1e-12).of(walked[i].late)
            assertThat(marked[i].adrenaline).isEqualTo(0.0)  // not hard enough for the liver to make up for the uptake
        }
        // the longer it runs, the more the late pool fills, less and less for each further minute
        val late = listOf(30L, 60L, 90L, 120L).map { length -> run(minutes(0, length.toInt()), workout = 1L..length, workoutIntensity = 1.0).last().late }
        for (i in 1 until late.size) assertThat(late[i]).isGreaterThan(late[i - 1])
        assertThat(late[3] - late[2]).isLessThan(late[1] - late[0])
    }

    @Test
    fun stepsDuringAWorkoutCountOnlyWhereTheyAreMoreIntense() {
        val workoutOnly = run(minutes(0, 60), workout = 1L..30L, workoutIntensity = 1.0)
        // walking between machines (110 steps/min, intensity 0.6) adds nothing on top of the workout
        val withWalking = run(minutes(110, 30) + minutes(0, 30), workout = 1L..30L, workoutIntensity = 1.0)
        assertThat(withWalking.last().late).isWithin(1e-12).of(workoutOnly.last().late)
        // running at 160 steps/min (intensity 1.6) counts as the run, above the workout's 1
        val running = run(minutes(160, 30) + minutes(0, 30))
        val runningInWorkout = run(minutes(160, 30) + minutes(0, 30), workout = 1L..30L, workoutIntensity = 1.0)
        assertThat(runningInWorkout.last().late).isWithin(1e-12).of(running.last().late)
        // and steps after the workout count as usual
        val walkAfter = run(minutes(0, 30) + minutes(130, 30), workout = 1L..30L, workoutIntensity = 1.0)
        assertThat(walkAfter.last().late).isGreaterThan(workoutOnly.last().late)
    }

    @Test
    fun theAdrenalineShareFollowsTheWorkoutsIntensity() {
        assertThat(ActivityCurve.adrenalineShare(0.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.adrenalineShare(1.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.adrenalineShare(1.2)).isEqualTo(0.0)
        assertThat(ActivityCurve.adrenalineShare(1.4)).isWithin(1e-12).of(0.5)
        assertThat(ActivityCurve.adrenalineShare(1.6)).isEqualTo(1.0)
        assertThat(ActivityCurve.adrenalineShare(2.0)).isEqualTo(1.0)
        assertThat(ActivityCurve.adrenalineShare(Double.NaN)).isEqualTo(0.0)
    }

    @Test
    fun aHardWorkoutHoldsTheUptakeBackUntilItEnds() {
        // 90 minutes marked at 1.6: the liver makes up for all of the muscle's uptake, building up over minutes
        val marked = run(minutes(0, 300), workout = 1L..90L, workoutIntensity = 1.6)
        assertThat(marked[29].adrenaline).isWithin(1e-12).of(1.0 - exp(-30.0 / ActivityCurve.ADRENALINE_MINUTES))
        for (i in 29 until 90) {
            val full = ActivityCurve.UPTAKE_MGDL_PER_HOUR * (marked[i].fast + marked[i].carry)
            assertThat(uptake(marked[i])).isAtMost(0.0025 * full)
            // the basal rate and the ISF take the recovery part
            assertThat(ratio(marked[i])).isEqualTo(ActivityCurve.ratio(marked[i], 1.0))
        }
        // once it ends the adrenaline fades within minutes, while the carry-over pool's uptake goes on: the uptake comes
        // after, mg/dL an hour, mostly within half an hour
        assertThat(marked[104].adrenaline).isWithin(1e-12).of((1.0 - exp(-90.0 / ActivityCurve.ADRENALINE_MINUTES)) * exp(-15.0 / ActivityCurve.ADRENALINE_MINUTES))
        val after = listOf(94, 99, 104, 109, 119, 129).map { uptake(marked[it]) }
        val expected = listOf(73.4, 50.5, 29.5, 16.9, 5.7, 2.0)
        for (i in after.indices) assertThat(after[i]).isWithin(0.05).of(expected[i])
        // the pools themselves fill as running at 160 steps/min (intensity 1.6) would, which raises no adrenaline: a
        // runner's cadence says little about how hard the run is. The recovery part, the ISF's ratio, is the same.
        val ran = run(minutes(160, 90) + minutes(0, 210))
        for (i in ran.indices) {
            assertThat(marked[i].fast).isWithin(1e-12).of(ran[i].fast)
            assertThat(marked[i].carry).isWithin(1e-12).of(ran[i].carry)
            assertThat(marked[i].late).isWithin(1e-12).of(ran[i].late)
            assertThat(ran[i].adrenaline).isEqualTo(0.0)
        }
        assertThat(ratio(ran[59])).isEqualTo(0.89)
        assertThat(ratio(marked[59])).isEqualTo(0.89)
        assertThat(uptake(ran[59])).isWithin(0.05).of(175.7)
    }

    @Test
    fun aWorkoutBetweenModerateAndHardHalvesTheUptake() {
        // marked at 1.4 against running at 150 steps/min (also 1.4): after 45 minutes the liver makes up for half
        val marked = run(minutes(0, 45), workout = 1L..45L, workoutIntensity = 1.4).last()
        val ran = run(minutes(150, 45)).last()
        assertThat(marked.adrenaline).isWithin(1e-3).of(0.5)
        assertThat(uptake(marked)).isWithin(1e-3 * uptake(ran)).of(0.5 * uptake(ran))
    }

    @Test
    fun advancingInOneGoEqualsAdvancingEveryMinuteThroughAHardWorkout() {
        val steps = minutes(0, 3) + minutes(110, 10) + listOf(150, 0, 30, 120) + minutes(0, 20) + minutes(90, 5)
        val workout = 6L..30L
        val everyMinute = run(steps, workout = workout, workoutIntensity = 1.5).last()
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val (_, inOneGo) = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG, workout, 1.5)
        val (half, firstHalf) = ActivityCurve.advance(0, State(), 21, minutes.filter { it.first <= 20 }, LAG, workout, 1.5)
        val (_, inTwoGoes) = ActivityCurve.advance(half, firstHalf, steps.size + 1L, minutes.filter { it.first > ActivityCurve.neededAfter(half) }, LAG, workout, 1.5)
        assertThat(everyMinute.adrenaline).isGreaterThan(0.05)
        for (s in listOf(inOneGo, inTwoGoes)) {
            assertThat(s.fast).isWithin(1e-12).of(everyMinute.fast)
            assertThat(s.carry).isWithin(1e-12).of(everyMinute.carry)
            assertThat(s.late).isWithin(1e-12).of(everyMinute.late)
            assertThat(s.adrenaline).isWithin(1e-12).of(everyMinute.adrenaline)
        }
    }

    @Test
    fun aListOfOneWorkoutCountsAsTheWorkoutAlone() {
        val steps = minutes(0, 3) + minutes(110, 10) + minutes(0, 40)
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val workout = 6L..30L
        val alone = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG, workout, 1.5)
        val listed = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG, listOf(ActivityCurve.Workout(workout, 1.5)))
        assertThat(listed).isEqualTo(alone)
        assertThat(ActivityCurve.pendingIntensities(20, minutes, listOf(ActivityCurve.Workout(workout, 1.5))).toList())
            .isEqualTo(ActivityCurve.pendingIntensities(20, minutes, workout, 1.5).toList())
        // no workout, or one at intensity 0, counts the steps alone
        val none = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG)
        assertThat(ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG, emptyList())).isEqualTo(none)
        assertThat(ActivityCurve.advance(0, State(), steps.size + 1L, minutes, LAG, listOf(ActivityCurve.Workout(workout, 0.0)))).isEqualTo(none)
    }

    @Test
    fun twoWorkoutsCountEachInItsOwnMinutesAndTheHigherWhereTheyMeet() {
        val minutes = emptyList<Pair<Long, Int>>()
        val first = ActivityCurve.Workout(1L..30L, 1.0)
        val second = ActivityCurve.Workout(61L..90L, 1.6)
        val (_, both) = ActivityCurve.advance(0, State(), 151, minutes, LAG, listOf(first, second))
        // the same as the first counted alone up to minute 60, then the second from there on
        val (mid, firstAlone) = ActivityCurve.advance(0, State(), 61, minutes, LAG, listOf(first))
        val (_, thenSecond) = ActivityCurve.advance(mid, firstAlone, 151, minutes, LAG, listOf(second))
        assertThat(both).isEqualTo(thenSecond)
        // where two meet, each minute counts at the higher of the two, the adrenaline share too
        val (_, overlapping) = ActivityCurve.advance(0, State(), 91, minutes, LAG, listOf(ActivityCurve.Workout(1L..60L, 1.0), ActivityCurve.Workout(31L..60L, 1.6)))
        val (_, stepped) = ActivityCurve.advance(0, State(), 91, minutes, LAG, listOf(ActivityCurve.Workout(1L..30L, 1.0), ActivityCurve.Workout(31L..60L, 1.6)))
        assertThat(overlapping).isEqualTo(stepped)
        assertThat(ActivityCurve.pendingIntensities(32, minutes, listOf(ActivityCurve.Workout(1L..32L, 1.0), ActivityCurve.Workout(31L..40L, 1.6))).toList())
            .isEqualTo(listOf(1.0, 1.0, 1.6, 1.6))
    }

    @Test
    fun theStopNowForecastLeavesWhatThePoolsAndTheSensorStillHold() {
        // 30 minutes at 130 steps/min (intensity 1), then stop: the last 4 minutes still count in the 5-minute averages
        val walked = run(minutes(130, 30)).last()
        val pending = DoubleArray(ActivityCurve.SMOOTHING_MINUTES - 1) { 1.0 }
        val forecast = ActivityCurve.effortForecast(walked, pending, 1.0, LAG)
        assertThat(forecast).hasLength(ActivityCurve.FORECAST_MINUTES + 1)
        // mg/dL an hour: what the CGM shows now, a CGM lag behind the 106.4 the muscle is taking up
        assertThat(forecast[0]).isWithin(0.001).of(96.352)
        assertThat(forecast[0]).isWithin(1e-12).of(ActivityCurve.effortSeen(walked, 1.0))
        assertThat(ActivityCurve.effortUptake(walked, 1.0)).isWithin(0.001).of(106.410)
        // 18 minutes' worth of the visible uptake still to come: the (5 + 10) / 2 + 2 the pools hold -- 5 and 10 their
        // time constants, 2 the pending minutes -- and the 8 of the sensor's own lag on top
        val toCome = EffortAccounting.toCome(forecast)
        assertThat(toCome).isWithin(0.01).of(28.84)                            // mg/dL
        assertThat(toCome / forecast[0] * 60.0).isWithin(0.05).of(17.96)       // minutes' worth
        // without a CGM lag it is the pools' own 9.5 minutes, and the uptake in blood
        val unlagged = ActivityCurve.effortForecast(run(minutes(130, 30), cgmLag = 0.0).last(), pending, 1.0, cgmLag = 0.0)
        assertThat(unlagged[0]).isWithin(0.001).of(106.410)
        assertThat(EffortAccounting.toCome(unlagged) / unlagged[0] * 60.0).isWithin(0.05).of(9.51)
        // the sensor is still catching up when the steps stop, so the visible uptake rises for two more minutes and only
        // then fades; the late pool takes no part in it
        assertThat((0..10).maxBy { forecast[it] }).isEqualTo(2)
        for (k in 4..ActivityCurve.FORECAST_MINUTES) assertThat(forecast[k]).isLessThan(forecast[k - 1])
        assertThat(forecast.last()).isLessThan(1e-9)
        assertThat(ActivityCurve.effortForecast(walked.copy(late = 0.9), pending, 1.0, LAG).toList()).isEqualTo(forecast.toList())
        // the uptake and the forecast scale with the weight and with the pools, so how full they are changes neither the
        // shape nor the minutes' worth
        val doubled = ActivityCurve.effortForecast(walked, pending, 2.0, LAG)
        for (k in forecast.indices) assertThat(doubled[k]).isWithin(1e-9).of(2.0 * forecast[k])
        // 20 minutes after the walk the fast pool is the emptier of the two, so what is left is mostly carry-over, and
        // the sensor is by then nearly caught up: the minutes' worth falls back toward the pools' own
        val faded = ActivityCurve.effortForecast(ActivityCurve.rest(walked, 20, LAG), DoubleArray(4), 1.0, LAG)
        assertThat(EffortAccounting.toCome(faded) / faded[0] * 60.0).isWithin(0.05).of(10.71)
    }

    @Test
    fun theEffortCarriedOnHoldsTheUptakeUpForThoseMinutes() {
        // 30 minutes at 130 steps/min (intensity 1), the walk taken to carry on
        val walked = run(minutes(130, 30)).last()
        val pending = DoubleArray(ActivityCurve.SMOOTHING_MINUTES - 1) { 1.0 }
        val stopNow = ActivityCurve.effortForecast(walked, pending, 1.0, LAG)
        for (carryOn in listOf(10, 20, 30)) {
            val fc = ActivityCurve.effortForecast(walked, pending, 1.0, LAG, carryOn)
            // it holds at the uptake of the moment while it carries on, creeping up as the pools finish filling, and
            // then fades as stopping does
            assertThat(fc[carryOn]).isAtLeast(fc[0] * 0.99)
            assertThat(fc[carryOn]).isAtMost(fc[0] * 1.15)
            assertThat(fc[carryOn + 60]).isLessThan(0.05 * fc[0])
            // what is still to come is the carried-on minutes plus the 18 the pools and the sensor hold, and a little
            // more as they fill
            val minutes = EffortAccounting.toCome(fc) / fc[0] * 60.0
            assertThat(minutes).isAtLeast(carryOn + 19.0)
            assertThat(minutes).isAtMost(carryOn + 23.0)
        }
        // 0 is the stop-now forecast, and the carried-on minutes only ever add
        assertThat(ActivityCurve.effortForecast(walked, pending, 1.0, LAG, 0).toList()).isEqualTo(stopNow.toList())
        val longer = ActivityCurve.effortForecast(walked, pending, 1.0, LAG, 20)
        for (k in stopNow.indices) assertThat(longer[k]).isAtLeast(stopNow[k] - 1e-9)
    }

    @Test
    fun nothingIsCarriedOnOnceTheStepsHaveStopped() {
        // the effort carries on at the last minute's intensity: after a pause that is none, whatever the setting says
        val walked = run(minutes(110, 30) + minutes(0, 5)).last()
        val pending = ActivityCurve.pendingIntensities(35, (1L..30L).map { it to 110 })
        assertThat(pending.toList()).containsExactly(0.0, 0.0, 0.0, 0.0)
        assertThat(ActivityCurve.effortForecast(walked, pending, 1.0, LAG, 30).toList())
            .isEqualTo(ActivityCurve.effortForecast(walked, pending, 1.0, LAG, 0).toList())
    }

    @Test
    fun aShortBoutsUptakeStillRisesAfterItStops() {
        // the smoothing holds back most of a short bout's work: it reaches the pools after the steps stop
        for ((length, expected) in listOf(60 to 17.07, 20 to 19.81, 10 to 28.45, 5 to 56.06, 1 to 307.37)) {
            val state = run(minutes(130, length)).last()
            val pending = DoubleArray(ActivityCurve.SMOOTHING_MINUTES - 1) { k -> if (k >= ActivityCurve.SMOOTHING_MINUTES - 1 - length) 1.0 else 0.0 }
            val forecast = ActivityCurve.effortForecast(state, pending, 1.0, LAG)
            assertThat(EffortAccounting.toCome(forecast) / forecast[0] * 60.0).isWithin(0.05).of(expected)
        }
        // after a single minute the uptake peaks 8 minutes later: 4 as the 5-minute average empties, and the CGM lag on top
        val oneMinute = run(minutes(130, 1)).last()
        val forecast = ActivityCurve.effortForecast(oneMinute, doubleArrayOf(0.0, 0.0, 0.0, 1.0), 1.0, LAG)
        assertThat((0..15).maxBy { forecast[it] }).isEqualTo(8)
    }

    @Test
    fun aHardWorkoutsUptakeIsAllStillToCome() {
        // 90 minutes marked at 1.6: the liver makes up for all of it now, and the adrenaline fades within minutes
        val marked = run(minutes(0, 90), workout = 1L..90L, workoutIntensity = 1.6).last()
        val forecast = ActivityCurve.effortForecast(marked, DoubleArray(4) { 1.6 }, 1.0, LAG)
        assertThat(forecast[0]).isLessThan(0.01)
        assertThat(forecast.max()).isWithin(0.1).of(43.4)                       // the CGM lag spreads the peak
        assertThat(EffortAccounting.toCome(forecast)).isWithin(0.05).of(17.42)   // mg/dL, as a brisk walk leaves
    }

    @Test
    fun thePendingMinutesAreTheLastStepsAndWorkoutMinutes() {
        // minutes 97 to 100 still count in the averages of the minutes after 100
        val pending = ActivityCurve.pendingIntensities(100, listOf(95L to 130, 97L to 130, 99L to 100, 101L to 130))
        assertThat(pending.toList()).containsExactly(1.0, 0.0, ActivityCurve.intensity(100.0), 0.0).inOrder()
        // a workout marked by hand counts its minutes at its intensity at least, as advance counts them
        val inWorkout = ActivityCurve.pendingIntensities(100, listOf(99L to 160), 98L..100L, 1.0)
        assertThat(inWorkout.toList()).containsExactly(0.0, 1.0, ActivityCurve.intensity(160.0), 1.0).inOrder()
        // nothing to count
        assertThat(ActivityCurve.pendingIntensities(100, emptyList()).toList()).containsExactly(0.0, 0.0, 0.0, 0.0)
    }

    @Test
    fun aWorkoutRoundTripsAndABadOneIsIgnored() {
        val workout = ActivityWorkout(1_700_000_000_000L, 1_700_005_400_000L, 1.0)
        assertThat(ActivityWorkout.decode(workout.encode())).isEqualTo(workout)
        assertThat(workout.isRunning(1_700_000_000_000L)).isTrue()
        assertThat(workout.isRunning(1_700_005_400_000L)).isFalse()
        assertThat(ActivityWorkout.decode("")).isNull()
        assertThat(ActivityWorkout.decode("1,2")).isNull()
        assertThat(ActivityWorkout.decode("5,5,1.0")).isNull()       // ended as it started
        assertThat(ActivityWorkout.decode("1,2,0.0")).isNull()
        assertThat(ActivityWorkout.decode("1,2,NaN")).isNull()
    }

    @Test
    fun theCgmStageIsWorkedOutAgainFromTheRecordedPools() {
        // a day's worth of movement, recorded every 5 minutes as the loop records it
        val day = run(
            List(20) { 0 } + List(4) { listOf(60, 0, 0, 90, 100, 0, 0, 0, 45, 0) }.flatten() + minutes(0, 15) +
                minutes(110, 30) + minutes(0, 40) + minutes(150, 20) + minutes(0, 60)
        )
        val recorded = (4 until day.size step 5).map { (it + 1) * 60_000L to day[it] }
        val again = ActivityCurve.reseen(recorded, LAG)
        assertThat(again).hasSize(recorded.size)
        // the pools themselves are untouched, and only the stage is worked out afresh
        for (i in again.indices) assertThat(again[i].copy(seen = recorded[i].second.seen)).isEqualTo(recorded[i].second)
        // the sensor is taken as caught up where the record starts, and from there it tracks what the loop itself saw
        assertThat(again.first().seen).isWithin(1e-12).of(recorded.first().second.fast + recorded.first().second.carry)
        val errors = again.drop(1).mapIndexed { i, state ->
            abs(state.seen - recorded[i + 1].second.seen) * ActivityCurve.UPTAKE_MGDL_PER_HOUR
        }
        assertThat(errors.average()).isLessThan(0.5)          // mg/dL per hour
        assertThat(errors.max()).isLessThan(3.0)
        // without a lag the stage is the uptake in blood itself, whatever it held before
        for (state in ActivityCurve.reseen(recorded, 0.0))
            assertThat(state.seen).isWithin(1e-12).of((state.fast + state.carry) * (1.0 - state.adrenaline))
        // one run, or none, is nothing to work out
        assertThat(ActivityCurve.reseen(emptyList(), LAG)).isEmpty()
        assertThat(ActivityCurve.reseen(listOf(300_000L to State(0.4, 0.5, 0.1)), LAG))
            .containsExactly(State(0.4, 0.5, 0.1, seen = 0.4 + 0.5))
        // a gap longer than the stage can remember leaves it at the later pools
        val gapped = ActivityCurve.reseen(listOf(0L to State(1.0, 1.0, 0.5, seen = 2.0), 86_400_000L to State(0.0, 0.0, 0.1)), LAG)
        assertThat(gapped.last().seen).isWithin(1e-9).of(0.0)
    }

    @Test
    fun storedStateRoundTripsAndBadStateIsIgnored() {
        val s = State(0.1, 0.2, 0.3, 0.4, 0.15)
        assertThat(ActivityCurve.decode(ActivityCurve.encode(29_505_678L, s))).isEqualTo(29_505_678L to s)
        // a state stored before the adrenaline share reads as none, and one from before the CGM stage as a sensor that
        // has caught up with the uptake the pools hold
        assertThat(ActivityCurve.decode("29505678,0.1,0.2,0.3")).isEqualTo(29_505_678L to State(0.1, 0.2, 0.3, 0.0, 0.1 + 0.2))
        assertThat(ActivityCurve.decode("29505678,0.1,0.2,0.3,0.5")).isEqualTo(29_505_678L to State(0.1, 0.2, 0.3, 0.5, (0.1 + 0.2) * 0.5))
        assertThat(ActivityCurve.decode("")).isNull()
        assertThat(ActivityCurve.decode("1,2,3")).isNull()
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.4,0.5,0.6")).isNull()
        assertThat(ActivityCurve.decode("x,0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,-0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,NaN,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,1.5")).isNull()   // more than all of the uptake
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,-0.1")).isNull()
    }
}
