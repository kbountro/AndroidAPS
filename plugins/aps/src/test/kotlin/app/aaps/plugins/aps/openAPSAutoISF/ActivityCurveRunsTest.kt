package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurve.State
import app.aaps.plugins.aps.openAPSAutoISF.ActivityCurveRuns.Run
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class ActivityCurveRunsTest : TestBase() {

    @Mock lateinit var preferences: Preferences

    private var stored = ""
    private val t0 = 1_700_000_100_000L / 300_000L * 300_000L // at the start of a 5-minute slot
    private val min = 60_000L
    private val walked = State(fast = 0.5, carry = 0.75, late = 0.15, adrenaline = 0.0, seen = 1.1)

    @BeforeEach
    fun setup() {
        stored = ""
        whenever(preferences.get(StringNonKey.ActivityCurveRuns)).thenAnswer { stored }
        doAnswer { stored = it.getArgument(1); null }.whenever(preferences).put(eq(StringNonKey.ActivityCurveRuns), any<String>())
    }

    private fun runs() = ActivityCurveRuns(preferences)

    @Test
    fun nothingWithoutRuns() {
        assertThat(runs().runs()).isEmpty()
        assertThat(runs().firstTime()).isNull()
    }

    @Test
    fun keepsTheLastRunOfEachFiveMinutesAndSurvivesARestart() {
        val r = runs()
        r.record(Run(t0, State(), 1.0))
        r.record(Run(t0 + min, walked, 1.0))                     // the same 5 minutes: takes the place of the first
        r.record(Run(t0 + 5 * min, State(0.1234567, 0.2, 0.3, 0.4), null)) // a monitor that set no ratio
        r.record(Run(t0 + 10 * min, State(), 1.3))               // inactivity's ratio beside the curve
        val expected = listOf(
            Run(t0 + min, walked, 1.0),
            Run(t0 + 5 * min, State(0.123457, 0.2, 0.3, 0.4), null), // the pools to a millionth
            Run(t0 + 10 * min, State(), 1.3)
        )
        assertThat(runs().runs()).isEqualTo(expected)
        assertThat(runs().firstTime()).isEqualTo(t0 + min)
        assertThat(stored.split(';')[0]).isEqualTo("${t0 + min},0.5,0.75,0.15,0,1.1,1,${(t0 + min) / min}")
    }

    @Test
    fun leavesOutOlderAndBadRuns() {
        val r = runs()
        r.record(Run(t0 + 5 * min, walked, 1.0))
        r.record(Run(t0, walked, 1.0))                            // older than what is recorded
        r.record(Run(t0 + 10 * min, walked.copy(late = Double.NaN), 1.0))
        r.record(Run(t0 + 10 * min, walked.copy(fast = -0.1), 1.0))
        r.record(Run(t0 + 10 * min, walked.copy(adrenaline = 1.5), 1.0))
        r.record(Run(t0 + 10 * min, walked.copy(seen = ActivityCurveRuns.SEEN_MAX + 0.1), 1.0))   // more than the pools can hold
        r.record(Run(t0 + 10 * min, walked, 0.0))
        r.record(Run(t0 + 10 * min, walked, Double.NaN))
        assertThat(r.runs()).containsExactly(Run(t0 + 5 * min, walked, 1.0))
        // and so a stored list that is not in order or not well formed
        stored = "x;1,2;${t0},0.1,0.2,0.3,0,0.25,1;${t0 - min},0.1,0.2,0.3,0,0.25,1;${t0 + min},0.1,y,0.3,0,0.25,1;" +
            "${t0 + 2 * min},0.1,0.2,0.3,0,0.25,z;${t0 + 3 * min},0.1,0.2,0.3,2,0.25,1;" +
            "${t0 + 4 * min},0.1,0.2,0.3,0,24,1;${t0 + 5 * min},0,0,0,0,0,"
        assertThat(runs().runs())
            .containsExactly(Run(t0, State(0.1, 0.2, 0.3, 0.0, 0.25), 1.0), Run(t0 + 5 * min, State(), null)).inOrder()
    }

    @Test
    fun runsStoredBeforeTheCgmStageStillRead() {
        // six fields, no CGM stage: it reads as a sensor that has caught up with the uptake the pools hold
        stored = "${t0},0.5,0.75,0.15,0,1;${t0 + 5 * min},0.1,0.2,0.3,0.5,"
        assertThat(runs().runs()).containsExactly(
            Run(t0, walked.copy(seen = 1.25), 1.0), Run(t0 + 5 * min, State(0.1, 0.2, 0.3, 0.5, (0.1 + 0.2) * 0.5), null)
        ).inOrder()
        // the version before that kept what the basal rate cleared (mg/dL per hour) where the stage now stands: far above
        // anything a pool can hold, so those runs are thrown out and the step counts fill their time instead
        stored = "${t0},0.5,0.75,0.15,0,24,1;${t0 + 5 * min},0.1,0.2,0.3,0,28.613,"
        assertThat(runs().runs()).isEmpty()
    }

    @Test
    fun eachRunKeepsTheMinuteItsPoolsReached() {
        val r = runs()
        r.record(Run(t0, walked, 1.0, minute = t0 / min - 10))       // the loop waited for the watch's steps
        r.record(Run(t0 + 5 * min, walked, 1.0))
        assertThat(stored.split(';')[0]).isEqualTo("${t0},0.5,0.75,0.15,0,1.1,1,${t0 / min - 10}")
        assertThat(runs().runs()).containsExactly(Run(t0, walked, 1.0, t0 / min - 10), Run(t0 + 5 * min, walked, 1.0, (t0 + 5 * min) / min)).inOrder()
        // a run stored before the minute was kept is taken to be at the minute its time falls in
        stored = "${t0},0.5,0.75,0.15,0,1.1,1;${t0 + 5 * min},0.5,0.75,0.15,0,1.1,1,x"
        assertThat(runs().runs()).containsExactly(Run(t0, walked, 1.0, t0 / min))
    }

    @Test
    fun runsWorkedOutAgainReplaceThoseFromTheFirstOn() {
        val r = runs()
        for (i in 0..5) r.record(Run(t0 + i * 5 * min, State(late = i / 100.0), 1.0))
        val again = listOf(Run(t0 + 10 * min, walked, 1.0), Run(t0 + 15 * min, walked.copy(late = 0.2), 1.0), Run(t0 + 20 * min, walked.copy(late = Double.NaN), 1.0))
        r.replace(again)
        val expected = (0..1).map { Run(t0 + it * 5 * min, State(late = it / 100.0), 1.0) } + again.take(2)
        assertThat(r.runs()).isEqualTo(expected)               // what is not well formed is left out, and so are the later ones
        assertThat(runs().runs()).isEqualTo(expected)          // and it survives a restart
        r.replace(emptyList())
        assertThat(runs().runs()).isEqualTo(expected)
        r.record(Run(t0 + 30 * min, walked, 1.1))              // and the loop records on after them
        assertThat(runs().runs()).isEqualTo(expected + Run(t0 + 30 * min, walked, 1.1))
    }

    @Test
    fun earlierRunsFillOnlyTheTimeBeforeTheFirstRecordedOne() {
        val r = runs()
        r.record(Run(t0 + 60 * min, walked, 1.0))
        r.addEarlier(List(15) { i -> Run(t0 + i * 5 * min, State(late = i / 100.0), if (i == 3) null else 1.0) })
        val all = r.runs()
        assertThat(all.map { it.time }).isEqualTo((0..12).map { t0 + it * 5 * min })  // those from the recorded run on are left out
        assertThat(all[3].otherwise).isNull()
        assertThat(all.last()).isEqualTo(Run(t0 + 60 * min, walked, 1.0))
        // what is there already is not added a second time, and all of it survives a restart
        r.addEarlier(listOf(Run(t0 - 5 * min, State(), 1.0), Run(t0 + 10 * min, walked, 1.0)))
        assertThat(runs().runs()).isEqualTo(listOf(Run(t0 - 5 * min, State(), 1.0)) + all)
    }

    @Test
    fun keepsTwoDaysAndTheRunBeforeThem() {
        val r = runs()
        for (i in 0..600) r.record(Run(t0 + i * 5 * min, State(late = 0.001 * i), 1.0))  // 50 hours of runs
        val all = r.runs()
        assertThat(all.first().time).isEqualTo(t0 + 600 * 5 * min - ActivityCurveRuns.KEEP_MS - 5 * min)
        assertThat(all).hasSize(48 * 12 + 2)
    }
}
