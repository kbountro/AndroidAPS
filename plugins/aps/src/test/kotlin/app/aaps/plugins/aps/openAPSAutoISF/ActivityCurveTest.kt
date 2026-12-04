package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurve.State
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ActivityCurveTest {

    private fun blocks(state: State, steps: Int, n: Int): State {
        var s = state
        repeat(n) { s = ActivityCurve.step(s, steps) }
        return s
    }

    private fun ratio(state: State) = ActivityCurve.ratio(state, 1.0, 1.0, 0.5)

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
        var s = blocks(State(), 550, 6)
        assertThat(ratio(s)).isEqualTo(0.5)
        s = blocks(s, 0, 6)
        assertThat(ratio(s)).isWithin(0.011).of(0.53)  // 30 minutes after
        s = blocks(s, 0, 6)
        assertThat(ratio(s)).isWithin(0.011).of(0.71)  // 1 hour
        s = blocks(s, 0, 12)
        assertThat(ratio(s)).isWithin(0.011).of(0.84)  // 2 hours
        s = blocks(s, 0, 24)
        assertThat(ratio(s)).isWithin(0.011).of(0.89)  // 4 hours
        s = blocks(s, 0, 48)
        assertThat(ratio(s)).isWithin(0.011).of(0.93)  // 8 hours
    }

    @Test
    fun aFortyFiveMinuteRunLeavesAboutTwentyPercentForTheNightAfter() {
        var s = blocks(State(), 800, 9)  // 160 steps/min
        var sum = 0.0
        s = blocks(s, 0, 47)             // the next 4 hours (the 48th block below starts the night)
        repeat(96) { s = ActivityCurve.step(s, 0); sum += ratio(s) }
        assertThat(sum / 96).isWithin(0.015).of(0.80)
    }

    @Test
    fun separateSessionsAdd() {
        val sprint = listOf(700, 700, 625, 625, 625, 625, 500)
        fun run(withSprint: Boolean, withWalk: Boolean): List<State> {
            val out = mutableListOf<State>()
            var s = State()
            for (b in sprint) { s = ActivityCurve.step(s, if (withSprint) b else 0); out.add(s) }
            repeat(12) { s = ActivityCurve.step(s, 0); out.add(s) }
            repeat(6) { s = ActivityCurve.step(s, if (withWalk) 500 else 0); out.add(s) }
            repeat(36) { s = ActivityCurve.step(s, 0); out.add(s) }
            return out
        }
        val both = run(true, true)
        val sprintOnly = run(true, false)
        val walkOnly = run(false, true)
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
        val continuous = blocks(blocks(blocks(State(), 0, 1), 500, 12), 0, 11)
        val stopped = blocks(blocks(blocks(blocks(State(), 500, 6), 0, 1), 500, 6), 0, 11)
        assertThat(ratio(stopped)).isAtLeast(ratio(continuous))
        assertThat(stopped.late).isAtMost(continuous.late)
    }

    @Test
    fun theLatePartSaturates() {
        val s = blocks(State(), 650, 12 * 12)  // 12 hours at 130 steps/min, intensity 1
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
    fun advanceCountsMissingBlocksAsRestAndNoBlockTwice() {
        val start = State(fast = 0.3, carry = 0.4, late = 0.2)
        // nothing new: the block before the current one is already counted
        assertThat(ActivityCurve.advance(100, start, 101, emptyList())).isEqualTo(100L to start)
        // no steps for 12 blocks: rest
        val (last, rested) = ActivityCurve.advance(100, start, 113, emptyList())
        assertThat(last).isEqualTo(112L)
        assertThat(rested.late).isWithin(1e-12).of(ActivityCurve.rest(start, 12).late)
        // blocks already counted and the current block are left out; gaps between blocks are rest
        val (last2, s2) = ActivityCurve.advance(100, start, 106, listOf(99L to 500, 100L to 500, 102L to 500, 106L to 500))
        val expected = ActivityCurve.rest(ActivityCurve.step(ActivityCurve.rest(start, 1), 500), 3)
        assertThat(last2).isEqualTo(105L)
        assertThat(s2.fast).isWithin(1e-12).of(expected.fast)
        assertThat(s2.carry).isWithin(1e-12).of(expected.carry)
        assertThat(s2.late).isWithin(1e-12).of(expected.late)
    }

    @Test
    fun storedStateRoundTripsAndBadStateIsIgnored() {
        val s = State(0.1, 0.2, 0.3)
        assertThat(ActivityCurve.decode(ActivityCurve.encode(5_901_234L, s))).isEqualTo(5_901_234L to s)
        assertThat(ActivityCurve.decode("")).isNull()
        assertThat(ActivityCurve.decode("1,2,3")).isNull()
        assertThat(ActivityCurve.decode("x,0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,-0.1,0.2,0.3")).isNull()
        assertThat(ActivityCurve.decode("1,NaN,0.2,0.3")).isNull()
    }
}
