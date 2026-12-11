package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurve.State
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import kotlin.math.exp

class ActivityCurveTest {

    /**
     * Runs the curve a minute at a time over [steps] (steps in minute 1, 2, ...), as a loop running every minute would,
     * with a workout marked by hand over the minutes [workout] at [workoutIntensity].
     */
    private fun run(steps: List<Int>, start: State = State(), workout: LongRange = LongRange.EMPTY, workoutIntensity: Double = 0.0): List<State> {
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val out = mutableListOf<State>()
        var last = 0L
        var state = start
        for (m in 1L..steps.size) {
            val (l, s) = ActivityCurve.advance(last, state, m + 1, minutes.filter { it.first > ActivityCurve.neededAfter(last) && it.first <= m }, workout, workoutIntensity)
            last = l
            state = s
            out.add(s)
        }
        return out
    }

    /** What the tests' basal rate clears, mg/dL per hour: the muscle's uptake per unit of the pools is 2.5 times that. */
    private val basalGlucose = ActivityCurve.UPTAKE_MGDL_PER_HOUR / 2.5

    private fun ratio(state: State) = ActivityCurve.ratio(state, 1.0, 1.0, 0.5, basalGlucose)
    private fun minutes(steps: Int, n: Int) = List(n) { steps }

    /** A late pool holding [total], all of it in the first stage. */
    private fun late(total: Double) = List(ActivityCurve.LATE_STAGES) { if (it == 0) total else 0.0 }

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
    fun aBriskWalkReachesTheFloorAndFadesOverHours() {
        // 30 minutes at 110 steps/min, then rest
        val s = run(minutes(110, 30) + minutes(0, 480))
        assertThat(ratio(s[29])).isEqualTo(0.5)
        assertThat(ratio(s[59])).isWithin(0.011).of(0.51)   // 30 minutes after
        assertThat(ratio(s[89])).isWithin(0.011).of(0.69)   // 1 hour
        assertThat(ratio(s[149])).isWithin(0.011).of(0.81)  // 2 hours
        assertThat(ratio(s[269])).isWithin(0.011).of(0.85)  // 4 hours
        assertThat(ratio(s[509])).isWithin(0.011).of(0.89)  // 8 hours
    }

    @Test
    fun aFortyFiveMinuteRunTakesAboutAQuarterOffTheNightAfterAndLittleOffTheNextDay() {
        val s = run(minutes(160, 45) + minutes(0, 24 * 60))
        val night = (45 + 240 until 45 + 720).map { ratio(s[it]) }      // 4 to 12 hours after
        assertThat(night.average()).isWithin(0.015).of(0.73)
        val nextDay = (45 + 960 until 45 + 1440).map { ratio(s[it]) }   // 16 to 24 hours after
        assertThat(nextDay.average()).isWithin(0.015).of(0.96)
    }

    @Test
    fun aSessionsRecoveryHoldsForHoursThenEnds() {
        // 45 minutes at 130 steps/min (intensity 1), then a day of rest: the share of the late pool left of what it held
        // at the session's end (the smoothing of the last minutes still adds a little after it)
        val s = run(minutes(130, 45) + minutes(0, 24 * 60))
        val end = s[44].late
        for ((hours, left) in listOf(3 to 1.02, 8 to 0.72, 11 to 0.47, 17 to 0.13, 24 to 0.02))
            assertThat(s[44 + 60 * hours].late / end).isWithin(0.005).of(left)
        // at rest it only leaves from the last stage: it never grows
        for (i in 50 until s.size) assertThat(s[i].late).isAtMost(s[i - 1].late)
    }

    @Test
    fun restingIsSteppingWithNoWork() {
        // the minute's series and the rest worked out at once agree, over a minute as over hours
        val start = State(fast = 0.3, carry = 0.4, lateStages = listOf(0.08, 0.05, 0.04, 0.02, 0.01), adrenaline = 0.5)
        for (n in listOf(1, 60, 600)) {
            var stepped = start
            repeat(n) { stepped = ActivityCurve.step(stepped, 0.0) }
            val rested = ActivityCurve.rest(start, n.toLong())
            assertThat(stepped.fast).isWithin(1e-12).of(rested.fast)
            assertThat(stepped.carry).isWithin(1e-12).of(rested.carry)
            assertThat(stepped.adrenaline).isWithin(1e-12).of(rested.adrenaline)
            for (i in 0 until ActivityCurve.LATE_STAGES) assertThat(stepped.lateStages[i]).isWithin(1e-12).of(rested.lateStages[i])
        }
    }

    @Test
    fun everyMinuteAboveFortyStepsCountsSpreadOverFiveMinutes() {
        // a single minute at a walking pace counts (Tudor-Locke's minute bands), a fifth of it in each of 5 minutes
        val kitchen = run(listOf(90, 0, 0, 0, 0, 0, 0))
        var expected = State()
        for (i in 0 until ActivityCurve.SMOOTHING_MINUTES) {
            expected = ActivityCurve.step(expected, ActivityCurve.intensity(90.0) / ActivityCurve.SMOOTHING_MINUTES)
            assertThat(kitchen[i].fast).isWithin(1e-12).of(expected.fast)
            assertThat(kitchen[i].carry).isWithin(1e-12).of(expected.carry)
            assertThat(kitchen[i].late).isWithin(1e-12).of(expected.late)
        }
        assertThat(kitchen[5]).isEqualTo(ActivityCurve.rest(kitchen[4], 1))
        assertThat(kitchen.map { ratio(it) }).containsExactly(0.96, 0.94, 0.91, 0.89, 0.87, 0.89, 0.91).inOrder()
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
    fun stopAndGoMovesTheRatioSmoothly() {
        // errands: 2 minutes at 100 steps/min, a slow one and 2 still, 8 times: the ratio only goes down while they last,
        // where each minute straight in would jump back up in every pause
        val errands = run(minutes(0, 10) + List(8) { listOf(100, 100, 30, 0, 0) }.flatten() + minutes(0, 30)).map { ratio(it) }
        for (i in 11 until 50) assertThat(errands[i]).isAtMost(errands[i - 1])
        assertThat(errands[49]).isEqualTo(0.5)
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
            // the late pool adds less than the sum (saturation), and here, an hour apart, never less than either alone
            // (aSessionAfterAnotherCanLeaveALittleLessThanItAloneOnceTheFirstHasLeft)
            assertThat(both[i].late).isAtMost(sprintOnly[i].late + walkOnly[i].late + 1e-12)
            assertThat(both[i].late).isAtLeast(maxOf(sprintOnly[i].late, walkOnly[i].late))
            // so a walk after a sprint can only lower the ratio further
            assertThat(ratio(both[i])).isAtMost(minOf(ratio(sprintOnly[i]), ratio(walkOnly[i])))
        }
    }

    @Test
    fun aSessionAfterAnotherCanLeaveALittleLessThanItAloneOnceTheFirstHasLeft() {
        // a 60-minute walk, then 9 hours later a 45-minute run: what is left of the walk makes the run fill less
        // (saturation), and then leaves first, so that later in the night the two leave a little less than the run alone
        val gap = minutes(0, 9 * 60)
        val ran = minutes(160, 45)
        val night = minutes(0, 12 * 60)
        val both = run(minutes(110, 60) + gap + ran + night)
        val runOnly = run(minutes(0, 60) + gap + ran + night)
        val lowest = both.indices.minOf { both[it].late - runOnly[it].late }
        assertThat(lowest).isLessThan(0.0)
        assertThat(lowest).isAtLeast(-0.04)
        assertThat(both.indices.maxOf { ActivityCurve.isfRatio(both[it], 1.0) - ActivityCurve.isfRatio(runOnly[it], 1.0) }).isAtMost(0.031)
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
        val s = run(minutes(130, 48 * 60)).last()  // 2 days at 130 steps/min, intensity 1
        val steady = (1.0 / ActivityCurve.LATE_DOSE_MINUTES) / (1.0 / ActivityCurve.LATE_DOSE_MINUTES + 1.0 / ActivityCurve.LATE_MEAN_MINUTES)
        assertThat(s.late).isWithin(1e-4).of(steady)
        assertThat(s.late).isLessThan(1.0)
        // the work's fill passing through, every stage holds the same
        for (stage in s.lateStages) assertThat(stage).isWithin(1e-4).of(steady / ActivityCurve.LATE_STAGES)
    }

    @Test
    fun weightsAndFloorShapeTheRatio() {
        val fastOnly = State(fast = 0.15, carry = 0.05)
        assertThat(ActivityCurve.ratio(fastOnly, 1.0, 1.0, 0.2, basalGlucose)).isWithin(1e-12).of(0.5)
        assertThat(ActivityCurve.ratio(fastOnly, 0.5, 1.0, 0.2, basalGlucose)).isWithin(1e-12).of(0.75)
        assertThat(ActivityCurve.ratio(fastOnly, 0.0, 1.0, 0.2, basalGlucose)).isEqualTo(1.0)
        assertThat(ActivityCurve.ratio(fastOnly, 2.0, 1.0, 0.2, basalGlucose)).isEqualTo(0.2)  // the need cannot go below none
        val lateOnly = State(lateStages = late(0.25))
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 1.0, 0.5, basalGlucose)).isWithin(1e-12).of(0.8)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 2.0, 0.5, basalGlucose)).isWithin(1e-12).of(0.67)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 0.0, 0.5, basalGlucose)).isEqualTo(1.0)
        // the floor holds, and a floor of 1 turns the curve off
        assertThat(ActivityCurve.ratio(State(fast = 1.0), 1.0, 1.0, 0.6, basalGlucose)).isEqualTo(0.6)
        assertThat(ActivityCurve.ratio(State(fast = 1.0, lateStages = late(0.5)), 1.0, 1.0, 1.0, basalGlucose)).isEqualTo(1.0)
        // the last traces of the late pool count as no activity
        assertThat(ActivityCurve.ratio(State(lateStages = late(0.004)), 1.0, 1.0, 0.5, basalGlucose)).isEqualTo(1.0)
    }

    @Test
    fun theMusclesUptakeTakesTheSameInsulinOffAtAnyBasalRate() {
        val walking = State(fast = 0.1, carry = 0.1)   // 12 mg/dL an hour of uptake
        // a basal rate that clears 24 mg/dL an hour gives up half, one that clears 48 a quarter: 0.5 U/h either way at an
        // ISF of 24, from a basal rate of 1 U/h or of 2 U/h
        assertThat(ActivityCurve.effortPart(walking, 1.0, 24.0)).isWithin(1e-12).of(0.5)
        assertThat(ActivityCurve.effortPart(walking, 1.0, 48.0)).isWithin(1e-12).of(0.75)
        assertThat((1.0 - ActivityCurve.effortPart(walking, 1.0, 24.0)) * 1.0).isWithin(1e-12).of((1.0 - ActivityCurve.effortPart(walking, 1.0, 48.0)) * 2.0)
        // more than the basal rate clears takes all of it, and so does any uptake with no basal rate at all
        assertThat(ActivityCurve.effortPart(walking, 1.0, 10.0)).isEqualTo(0.0)
        assertThat(ActivityCurve.effortPart(walking, 1.0, 0.0)).isEqualTo(0.0)
        // no uptake leaves the basal rate whole, whatever it is
        assertThat(ActivityCurve.effortPart(State(lateStages = late(0.5)), 1.0, 0.0)).isEqualTo(1.0)
        assertThat(ActivityCurve.effortPart(walking, 0.0, 24.0)).isEqualTo(1.0)
    }

    @Test
    fun advancingInOneGoEqualsAdvancingEveryMinute() {
        val steps = minutes(0, 3) + listOf(60, 120, 120, 30, 0, 110, 150, 150, 0, 0, 0, 0, 0, 0, 90, 90, 90, 90) + minutes(0, 40)
        val everyMinute = run(steps).last()
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val (last, inOneGo) = ActivityCurve.advance(0, State(), steps.size + 1L, minutes)
        assertThat(last).isEqualTo(steps.size.toLong())
        assertThat(inOneGo.fast).isWithin(1e-12).of(everyMinute.fast)
        assertThat(inOneGo.carry).isWithin(1e-12).of(everyMinute.carry)
        for (i in 0 until ActivityCurve.LATE_STAGES) assertThat(inOneGo.lateStages[i]).isWithin(1e-12).of(everyMinute.lateStages[i])
    }

    @Test
    fun advanceCountsMissingMinutesAsRestAndNoMinuteTwice() {
        val start = State(fast = 0.3, carry = 0.4, lateStages = listOf(0.08, 0.05, 0.04, 0.02, 0.01))
        // nothing new: the minute before the current one is already counted
        assertThat(ActivityCurve.advance(100, start, 101, emptyList())).isEqualTo(100L to start)
        // no steps for 60 minutes: rest
        val (last, rested) = ActivityCurve.advance(100, start, 161, emptyList())
        assertThat(last).isEqualTo(160L)
        assertThat(rested.lateStages).isEqualTo(ActivityCurve.rest(start, 60).lateStages)
        // minutes already counted are not counted again, but take part in the averages of the minutes after them; the
        // current minute is left out: minute 101 averages minutes 97 to 101 and minute 102 minutes 98 to 102, 3 of them
        // with steps each
        val u = ActivityCurve.intensity(150.0) / ActivityCurve.SMOOTHING_MINUTES
        val (last2, s2) = ActivityCurve.advance(100, start, 103, listOf(95L to 150, 99L to 150, 100L to 150, 101L to 150, 103L to 150))
        val expected = ActivityCurve.step(ActivityCurve.step(start, 3 * u), 3 * u)
        assertThat(last2).isEqualTo(102L)
        assertThat(s2.fast).isWithin(1e-12).of(expected.fast)
        assertThat(s2.carry).isWithin(1e-12).of(expected.carry)
        for (i in 0 until ActivityCurve.LATE_STAGES) assertThat(s2.lateStages[i]).isWithin(1e-12).of(expected.lateStages[i])
    }

    @Test
    fun theIsfTakesTheLatePartOnly() {
        val lateOnly = State(lateStages = late(0.25))
        assertThat(ActivityCurve.isfRatio(lateOnly, 1.0)).isWithin(1e-12).of(0.8)
        assertThat(ActivityCurve.isfRatio(lateOnly, 2.0)).isWithin(1e-12).of(0.67)
        assertThat(ActivityCurve.isfRatio(lateOnly, 0.0)).isEqualTo(1.0)
        assertThat(ActivityCurve.isfRatio(State(fast = 1.0, carry = 0.5, lateStages = late(0.25)), 1.0)).isWithin(1e-12).of(0.8)
        assertThat(ActivityCurve.isfRatio(State(lateStages = late(0.9)), 2.0)).isEqualTo(ActivityCurve.ISF_RATIO_FLOOR)  // its own limit holds
        // a brisk 30-minute walk: the basal ratio at the floor while the ISF moves only by the recovery part, the two
        // meeting as the effort part fades
        val s = run(minutes(110, 30) + minutes(0, 480))
        assertThat(listOf(29, 59, 149, 509).map { ActivityCurve.isfRatio(s[it], 1.0) }).containsExactly(0.85, 0.85, 0.85, 0.89).inOrder()
        assertThat(ActivityCurve.effortPart(s[29], 1.0, basalGlucose)).isEqualTo(0.0)
        assertThat(ActivityCurve.effortPart(s[509], 1.0, basalGlucose)).isWithin(0.001).of(1.0)
        for (i in s.indices) assertThat(ratio(s[i])).isAtMost(ActivityCurve.isfRatio(s[i], 1.0))
    }

    @Test
    fun theFloorSettingBoundsTheBasalRatioAloneAndTheIsfRatioHasALimitOfItsOwn() {
        // the end of a brisk 30-minute walk: the effort part used up, the recovery part 0.85
        val walked = run(minutes(110, 30) + minutes(0, 10))[29]
        // whatever the floor set for the basal ratio, even 1, which leaves the basal rate alone, the ISF ratio stays the same
        for (floor in listOf(0.2, 0.5, 0.7, 1.0)) {
            assertThat(ActivityCurve.ratio(walked, 1.0, 1.0, floor, basalGlucose)).isEqualTo(floor)
            assertThat(ActivityCurve.isfRatio(walked, 1.0)).isEqualTo(0.85)
        }
        // the late pool saturates: at recovery weight 1 the ISF ratio stays above its limit even after a day at the top
        // intensity, at weight 2 the limit holds
        val endless = run(minutes(180, 24 * 60)).last()
        assertThat(ActivityCurve.isfRatio(endless, 1.0)).isEqualTo(0.52)
        assertThat(ActivityCurve.isfRatio(endless, 2.0)).isEqualTo(ActivityCurve.ISF_RATIO_FLOOR)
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
    fun aHardWorkoutHoldsTheEffortPartUpUntilItEnds() {
        // 90 minutes marked at 1.6: the liver makes up for all of the muscle's uptake, building up over minutes
        val marked = run(minutes(0, 300), workout = 1L..90L, workoutIntensity = 1.6)
        assertThat(marked[29].adrenaline).isWithin(1e-12).of(1.0 - exp(-30.0 / ActivityCurve.ADRENALINE_MINUTES))
        for (i in 29 until 90) {
            assertThat(ActivityCurve.effortPart(marked[i], 1.0, basalGlucose)).isAtLeast(0.98)
            // the basal rate then takes about the recovery part alone, as the ISF does
            assertThat(ratio(marked[i])).isWithin(0.011).of(ActivityCurve.isfRatio(marked[i], 1.0))
        }
        // once it ends the adrenaline fades within minutes, while the carry-over pool's uptake goes on: the cut comes after
        assertThat(marked[104].adrenaline).isWithin(1e-12).of((1.0 - exp(-90.0 / ActivityCurve.ADRENALINE_MINUTES)) * exp(-15.0 / ActivityCurve.ADRENALINE_MINUTES))
        for (i in 94 until 140) assertThat(ratio(marked[i])).isEqualTo(0.5)
        // the pools themselves fill as running at 160 steps/min (intensity 1.6) would, which raises no adrenaline: a
        // runner's cadence says little about how hard the run is. The recovery part, the ISF's ratio, is the same.
        val ran = run(minutes(160, 90) + minutes(0, 210))
        for (i in ran.indices) {
            assertThat(marked[i].fast).isWithin(1e-12).of(ran[i].fast)
            assertThat(marked[i].carry).isWithin(1e-12).of(ran[i].carry)
            assertThat(marked[i].late).isWithin(1e-12).of(ran[i].late)
            assertThat(ran[i].adrenaline).isEqualTo(0.0)
        }
        assertThat(ratio(ran[59])).isEqualTo(0.5)
        assertThat(ratio(marked[59])).isEqualTo(0.61)
    }

    @Test
    fun aWorkoutBetweenModerateAndHardHalvesTheUptake() {
        // marked at 1.4 against running at 150 steps/min (also 1.4): after 45 minutes the liver makes up for half
        val marked = run(minutes(0, 45), workout = 1L..45L, workoutIntensity = 1.4).last()
        val ran = run(minutes(150, 45)).last()
        assertThat(marked.adrenaline).isWithin(1e-3).of(0.5)
        val manyUnits = 1000.0  // a basal rate that clears far more than the uptake, so that no part reaches 0
        assertThat(1.0 - ActivityCurve.effortPart(marked, 1.0, manyUnits)).isWithin(1e-4).of(0.5 * (1.0 - ActivityCurve.effortPart(ran, 1.0, manyUnits)))
    }

    @Test
    fun advancingInOneGoEqualsAdvancingEveryMinuteThroughAHardWorkout() {
        val steps = minutes(0, 3) + minutes(110, 10) + listOf(150, 0, 30, 120) + minutes(0, 20) + minutes(90, 5)
        val workout = 6L..30L
        val everyMinute = run(steps, workout = workout, workoutIntensity = 1.5).last()
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val (_, inOneGo) = ActivityCurve.advance(0, State(), steps.size + 1L, minutes, workout, 1.5)
        val (half, firstHalf) = ActivityCurve.advance(0, State(), 21, minutes.filter { it.first <= 20 }, workout, 1.5)
        val (_, inTwoGoes) = ActivityCurve.advance(half, firstHalf, steps.size + 1L, minutes.filter { it.first > ActivityCurve.neededAfter(half) }, workout, 1.5)
        assertThat(everyMinute.adrenaline).isGreaterThan(0.05)
        for (s in listOf(inOneGo, inTwoGoes)) {
            assertThat(s.fast).isWithin(1e-12).of(everyMinute.fast)
            assertThat(s.carry).isWithin(1e-12).of(everyMinute.carry)
            assertThat(s.late).isWithin(1e-12).of(everyMinute.late)
            assertThat(s.adrenaline).isWithin(1e-12).of(everyMinute.adrenaline)
        }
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
    fun storedStateRoundTripsAndBadStateIsIgnored() {
        val s = State(0.1, 0.2, listOf(0.3, 0.2, 0.1, 0.05, 0.01), 0.4)
        assertThat(ActivityCurve.encode(29_505_678L, s)).isEqualTo("29505678,0.1,0.2,0.3,0.2,0.1,0.05,0.01,0.4")
        assertThat(ActivityCurve.decode(ActivityCurve.encode(29_505_678L, s))).isEqualTo(29_505_678L to s)
        // a state stored before the late pool's stages: the late pool spread evenly over them, so that it fades at first
        // about as fast as the one pool did (1 / LATE_MEAN_MINUTES of it a minute, where it faded 1 / 600)
        val spread = List(ActivityCurve.LATE_STAGES) { 0.3 / ActivityCurve.LATE_STAGES }
        assertThat(ActivityCurve.decode("29505678,0.1,0.2,0.3,0.4")).isEqualTo(29_505_678L to State(0.1, 0.2, spread, 0.4))
        assertThat(ActivityCurve.rest(State(lateStages = spread), 1).late).isWithin(1e-6).of(0.3 * exp(-1.0 / ActivityCurve.LATE_MEAN_MINUTES))
        // and one from before the adrenaline share reads as none
        assertThat(ActivityCurve.decode("29505678,0.1,0.2,0.3")).isEqualTo(29_505_678L to State(0.1, 0.2, spread))
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.3,0.3,0.3,0.3,0.4")).isNull()   // a late pool above 1
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.2,0.1,0.05,0.01,1.5")).isNull()  // more than all of the uptake
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,-0.2,0.1,0.05,0.01,0.4")).isNull()
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.2,0.1,0.05,0.4")).isNull()        // a stage short
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.2,0.1,0.05,0.01,0.0,0.4")).isNull() // a stage too many
        assertThat(ActivityCurve.decode("")).isNull()
        assertThat(ActivityCurve.decode("1,2,3")).isNull()
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,0.4,0.5")).isNull()
        assertThat(ActivityCurve.decode("x,0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,-0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,NaN,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,1.5")).isNull()   // more than all of the uptake
        assertThat(ActivityCurve.decode("1,0.1,0.2,0.3,-0.1")).isNull()
    }
}
