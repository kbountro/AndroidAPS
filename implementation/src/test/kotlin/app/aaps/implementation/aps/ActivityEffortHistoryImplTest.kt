package app.aaps.implementation.aps

import app.aaps.core.interfaces.aps.ActivityEffortHistory
import app.aaps.core.interfaces.aps.ActivityEffortHistory.Entry
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class ActivityEffortHistoryImplTest : TestBase() {

    @Mock lateinit var preferences: Preferences

    private var stored = ""
    private val t0 = 1_700_000_100_000L / 300_000L * 300_000L // at the start of a 5-minute slot
    private val min = 60_000L

    @BeforeEach
    fun setup() {
        stored = ""
        whenever(preferences.get(StringNonKey.ActivityEffortHistory)).thenAnswer { stored }
        doAnswer { stored = it.getArgument(1); null }.whenever(preferences).put(eq(StringNonKey.ActivityEffortHistory), any<String>())
    }

    private fun history() = ActivityEffortHistoryImpl(preferences)

    @Test
    fun nothingWithoutRecords() {
        assertThat(history().uptakeAt(t0)).isEqualTo(0.0)
        assertThat(history().firstTime()).isNull()
    }

    @Test
    fun aRunsUptakeHoldsUntilTheNextOneAndSurvivesARestart() {
        val h = history()
        h.record(t0, 55.0, 55.0)
        h.record(t0 + min, 63.847, 63.847)                                  // the same 5 minutes: takes the place of the first
        h.record(t0 + 5 * min, 20.0, 20.0)
        // rounded to a hundredth, and in force from its own time until the next run
        assertThat(h.uptakeAt(t0 + min)).isEqualTo(63.85)
        assertThat(h.uptakeAt(t0 + 4 * min)).isEqualTo(63.85)
        assertThat(h.uptakeAt(t0 + 5 * min)).isEqualTo(20.0)
        assertThat(h.uptakeAt(t0)).isEqualTo(0.0)                    // before the first entry
        assertThat(h.firstTime()).isEqualTo(t0 + min)
        // a loop that stopped: the last run holds for HOLD_MS, then nothing
        assertThat(h.uptakeAt(t0 + 5 * min + ActivityEffortHistory.HOLD_MS)).isEqualTo(20.0)
        assertThat(h.uptakeAt(t0 + 5 * min + ActivityEffortHistory.HOLD_MS + 1)).isEqualTo(0.0)
        // and all of it is there again after a restart
        assertThat(history().uptakeAt(t0 + min)).isEqualTo(63.85)
        assertThat(stored).isEqualTo("${t0 + min},63.85,63.85;${t0 + 5 * min},20.0,20.0")
    }

    @Test
    fun theLatestForecastIsKeptForTheGraphAndNotStored() {
        val h = history()
        assertThat(h.forecast).isNull()
        h.forecast = ActivityEffortHistory.Forecast(t0, doubleArrayOf(55.0, 54.0, 53.0), 1.8)
        assertThat(h.forecast?.uptake?.get(1)).isEqualTo(54.0)
        assertThat(h.forecast?.glucose).isEqualTo(1.8)
        assertThat(stored).isEmpty()
    }

    @Test
    fun aRunTheSensorHasNotCaughtUpWithStillCounts() {
        // the first minutes of a bout: the muscle is taking glucose up and the CGM shows none of it yet, so the run is not
        // a run of no uptake at all and the stretch of none ends there
        val h = history()
        h.record(t0, 0.0, 0.0)
        h.record(t0 + 5 * min, 0.0, 12.0)
        h.record(t0 + 10 * min, 8.0, 30.0)
        assertThat(h.uptakeAt(t0 + 5 * min)).isEqualTo(0.0)
        assertThat(h.inBloodAt(t0 + 5 * min)).isEqualTo(12.0)
        assertThat(stored).isEqualTo("${t0},0.0,0.0;${t0 + 5 * min},0.0,12.0;${t0 + 10 * min},8.0,30.0")
    }

    @Test
    fun aStretchOfNoUptakeKeepsOnlyItsFirstRun() {
        val h = history()
        h.record(t0, 55.0, 55.0)
        for (k in 1..10) h.record(t0 + k * 5 * min, 0.0, 0.0)
        assertThat(stored).isEqualTo("${t0},55.0,55.0;${t0 + 5 * min},0.0,0.0")
        assertThat(h.uptakeAt(t0 + 50 * min)).isEqualTo(0.0)
        // and a run with an uptake starts a stretch of its own again
        h.record(t0 + 55 * min, 30.0, 30.0)
        assertThat(h.uptakeAt(t0 + 55 * min)).isEqualTo(30.0)
        // a run that replaces an uptake with none inside a 5-minute slot leaves the stretch where it began
        val h2 = history()
        h2.record(t0 + 60 * min, 0.0, 0.0)
        h2.record(t0 + 65 * min, 10.0, 10.0)
        h2.record(t0 + 66 * min, 0.0, 0.0)
        assertThat(h2.uptakeAt(t0 + 65 * min)).isEqualTo(0.0)
        assertThat(h2.uptakeAt(t0 + 60 * min)).isEqualTo(0.0)
    }

    @Test
    fun leavesOutOlderAndBadRuns() {
        val h = history()
        h.record(t0 + 5 * min, 55.0, 55.0)
        h.record(t0, 20.0, 20.0)                                          // older than what is recorded
        h.record(t0 + 10 * min, -1.0, -1.0)
        h.record(t0 + 10 * min, Double.NaN, Double.NaN)
        h.record(t0 + 10 * min, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        assertThat(h.uptakeAt(t0 + 10 * min)).isEqualTo(55.0)
        assertThat(h.firstTime()).isEqualTo(t0 + 5 * min)
        // and so a stored list that is not in order or not well formed
        stored = "x;1;${t0},10;${t0 - min},20;${t0 + min},y;${t0 + 2 * min},-5;${t0 + 5 * min},30,28;${t0 + 6 * min},1,z"
        val loaded = history()
        assertThat(loaded.uptakeAt(t0)).isEqualTo(10.0)
        assertThat(loaded.uptakeAt(t0 + 5 * min)).isEqualTo(30.0)
        assertThat(loaded.inBloodAt(t0 + 5 * min)).isEqualTo(28.0)
        // a row from before the uptake in blood was kept reads as the same for both
        assertThat(loaded.inBloodAt(t0)).isEqualTo(10.0)
        assertThat(loaded.firstTime()).isEqualTo(t0)
    }

    @Test
    fun earlierRunsFillOnlyTheTimeBeforeTheFirstRecordedOne() {
        val h = history()
        h.record(t0 + 60 * min, 55.0, 55.0)
        h.addEarlier((0..14).map { Entry(t0 + it * 5 * min, it.toDouble(), 2.0 * it) })
        assertThat(h.firstTime()).isEqualTo(t0)                      // the first, 0, opens a stretch of none
        assertThat(h.uptakeAt(t0 + 25 * min)).isEqualTo(5.0)
        assertThat(h.inBloodAt(t0 + 25 * min)).isEqualTo(10.0)
        assertThat(h.uptakeAt(t0 + 55 * min)).isEqualTo(11.0)        // those from the recorded run on are left out
        assertThat(h.uptakeAt(t0 + 60 * min)).isEqualTo(55.0)
        // what is there already is not added a second time
        h.addEarlier(listOf(Entry(t0 + 30 * min, 99.0, 99.0)))
        assertThat(h.uptakeAt(t0 + 30 * min)).isEqualTo(6.0)
    }

    @Test
    fun replacingRewritesFromTheFirstNewEntryOn() {
        val h = history()
        for (k in 0..10) h.record(t0 + k * 5 * min, 10.0 * k, 10.0 * k)
        h.replace((5..10).map { Entry(t0 + it * 5 * min, 1.0, 2.0) })
        assertThat(h.uptakeAt(t0 + 4 * 5 * min)).isEqualTo(40.0)     // what is before stays
        for (k in 5..10) assertThat(h.uptakeAt(t0 + k * 5 * min)).isEqualTo(1.0)
        for (k in 5..10) assertThat(h.inBloodAt(t0 + k * 5 * min)).isEqualTo(2.0)
        // nothing to replace with changes nothing
        h.replace(emptyList())
        assertThat(h.uptakeAt(t0 + 10 * 5 * min)).isEqualTo(1.0)
    }

    @Test
    fun keepsTwoDaysAndTheEntryBeforeThem() {
        val h = history()
        for (k in 0..600) h.record(t0 + k * 5 * min, 1.0 + k, 1.0 + k)        // 50 hours of runs
        assertThat(h.firstTime()).isEqualTo(t0 + 600 * 5 * min - ActivityEffortHistory.KEEP_MS - 5 * min)
        assertThat(stored.split(';')).hasSize(48 * 12 + 2)
    }
}
