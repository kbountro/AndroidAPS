package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurve.State
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ActivityCurveTest {

    /** Runs the curve a minute at a time over [steps] (steps in minute 1, 2, ...), as a loop running every minute would. */
    private fun run(steps: List<Int>, start: State = State()): List<State> {
        val minutes = steps.mapIndexed { i, n -> (i + 1).toLong() to n }.filter { it.second > 0 }
        val out = mutableListOf<State>()
        var last = 0L
        var state = start
        for (m in 1L..steps.size) {
            val (l, s) = ActivityCurve.advance(last, state, m + 1, minutes.filter { it.first > last - ActivityCurve.GATE_MINUTES && it.first <= m })
            last = l
            state = s
            out.add(s)
        }
        return out
    }

    private fun ratio(state: State) = ActivityCurve.ratio(state, 1.0, 1.0, 0.5)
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
    fun aBriskWalkReachesTheFloorAndFadesOverHours() {
        // 30 minutes at 110 steps/min, then rest: the same numbers as the design's simulation
        val s = run(minutes(110, 30) + minutes(0, 480))
        assertThat(ratio(s[29])).isEqualTo(0.5)
        assertThat(ratio(s[59])).isWithin(0.011).of(0.54)   // 30 minutes after
        assertThat(ratio(s[89])).isWithin(0.011).of(0.72)   // 1 hour
        assertThat(ratio(s[149])).isWithin(0.011).of(0.84)  // 2 hours
        assertThat(ratio(s[269])).isWithin(0.011).of(0.90)  // 4 hours
        assertThat(ratio(s[509])).isWithin(0.011).of(0.93)  // 8 hours
    }

    @Test
    fun aFortyFiveMinuteRunLeavesAboutTwentyPercentForTheNightAfter() {
        val s = run(minutes(160, 45) + minutes(0, 720))
        val night = (45 + 240 until 45 + 720).map { ratio(s[it]) }
        assertThat(night.average()).isWithin(0.015).of(0.80)
    }

    @Test
    fun theGateKeepsMovingAroundTheHouseOut() {
        // a minute or two at a walking pace among still minutes: under 200 steps in any 5 minutes
        for (s in run(listOf(0, 0, 90, 0, 0, 0, 0, 60, 90, 0, 0, 0, 0))) assertThat(s).isEqualTo(State())
        // a third minute at 90 takes the 5 minutes past 200 steps: that minute counts, at its own pace
        val walk = run(listOf(90, 90, 90))
        assertThat(walk[1]).isEqualTo(State())
        assertThat(walk[2]).isEqualTo(ActivityCurve.step(State(), ActivityCurve.intensity(90.0)))
    }

    @Test
    fun stopAndGoCountsItsFastMinutesAtTheirPace() {
        // 2 minutes at 120 and 3 still, for half an hour, against the same steps spread evenly (48 a minute)
        val stopAndGo = run(List(6) { listOf(120, 120, 0, 0, 0) }.flatten()).last()
        val even = run(minutes(48, 30)).last()
        assertThat(stopAndGo.late).isGreaterThan(5 * even.late)
        assertThat(ratio(stopAndGo)).isLessThan(ratio(even))
        // a slow minute inside a walk counts nothing: the pools only fade that minute
        val slow = run(listOf(110, 110, 110, 30))
        assertThat(slow[3]).isEqualTo(ActivityCurve.rest(slow[2], 1))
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
            // the late part adds less than the sum (saturation), never less than either alone
            assertThat(both[i].late).isAtMost(sprintOnly[i].late + walkOnly[i].late + 1e-12)
            assertThat(both[i].late).isAtLeast(maxOf(sprintOnly[i].late, walkOnly[i].late))
            // so a walk after a sprint can only lower the ratio further
            assertThat(ratio(both[i])).isAtMost(minOf(ratio(sprintOnly[i]), ratio(walkOnly[i])))
        }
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
        val steady = (1.0 / ActivityCurve.LATE_DOSE_MINUTES) / (1.0 / ActivityCurve.LATE_DOSE_MINUTES + 1.0 / ActivityCurve.LATE_MINUTES)
        assertThat(s.late).isWithin(1e-3).of(steady)
        assertThat(s.late).isLessThan(1.0)
    }

    @Test
    fun weightsAndFloorShapeTheRatio() {
        val fastOnly = State(fast = 0.15, carry = 0.05)
        assertThat(ActivityCurve.ratio(fastOnly, 1.0, 1.0, 0.2)).isWithin(1e-12).of(0.5)
        assertThat(ActivityCurve.ratio(fastOnly, 0.5, 1.0, 0.2)).isWithin(1e-12).of(0.75)
        assertThat(ActivityCurve.ratio(fastOnly, 0.0, 1.0, 0.2)).isEqualTo(1.0)
        assertThat(ActivityCurve.ratio(fastOnly, 2.0, 1.0, 0.2)).isEqualTo(0.2)  // the need cannot go below none
        val lateOnly = State(late = 0.25)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 1.0, 0.5)).isWithin(1e-12).of(0.8)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 2.0, 0.5)).isWithin(1e-12).of(0.67)
        assertThat(ActivityCurve.ratio(lateOnly, 1.0, 0.0, 0.5)).isEqualTo(1.0)
        // the floor holds, and a floor of 1 turns the curve off
        assertThat(ActivityCurve.ratio(State(fast = 1.0), 1.0, 1.0, 0.6)).isEqualTo(0.6)
        assertThat(ActivityCurve.ratio(State(fast = 1.0, late = 0.5), 1.0, 1.0, 1.0)).isEqualTo(1.0)
        // the last traces of the late part count as no activity
        assertThat(ActivityCurve.ratio(State(late = 0.004), 1.0, 1.0, 0.5)).isEqualTo(1.0)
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
        assertThat(inOneGo.late).isWithin(1e-12).of(everyMinute.late)
    }

    @Test
    fun advanceCountsMissingMinutesAsRestAndNoMinuteTwice() {
        val start = State(fast = 0.3, carry = 0.4, late = 0.2)
        // nothing new: the minute before the current one is already counted
        assertThat(ActivityCurve.advance(100, start, 101, emptyList())).isEqualTo(100L to start)
        // no steps for 60 minutes: rest
        val (last, rested) = ActivityCurve.advance(100, start, 161, emptyList())
        assertThat(last).isEqualTo(160L)
        assertThat(rested.late).isWithin(1e-12).of(ActivityCurve.rest(start, 60).late)
        // minutes already counted and the current minute are left out, but the ones before still open the gate
        val (last2, s2) = ActivityCurve.advance(100, start, 103, listOf(99L to 150, 100L to 150, 101L to 150, 103L to 150))
        val expected = ActivityCurve.rest(ActivityCurve.step(start, ActivityCurve.intensity(150.0)), 1)
        assertThat(last2).isEqualTo(102L)
        assertThat(s2.fast).isWithin(1e-12).of(expected.fast)
        assertThat(s2.carry).isWithin(1e-12).of(expected.carry)
        assertThat(s2.late).isWithin(1e-12).of(expected.late)
    }

    @Test
    fun storedStateRoundTripsAndBadStateIsIgnored() {
        val s = State(0.1, 0.2, 0.3)
        assertThat(ActivityCurve.decode(ActivityCurve.encode(29_505_678L, s))).isEqualTo(29_505_678L to s)
        assertThat(ActivityCurve.decode("")).isNull()
        assertThat(ActivityCurve.decode("1,2,3")).isNull()
        assertThat(ActivityCurve.decode("x,0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,-0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,NaN,0.2,0.3")).isNull()
    }
}
