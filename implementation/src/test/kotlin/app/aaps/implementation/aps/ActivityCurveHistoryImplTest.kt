package app.aaps.implementation.aps

import app.aaps.core.interfaces.aps.ActivityCurveHistory.Entry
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

class ActivityCurveHistoryImplTest : TestBase() {

    @Mock lateinit var preferences: Preferences

    private var stored = ""
    private val t0 = 1_700_000_100_000L / 300_000L * 300_000L // at the start of a 5-minute slot
    private val min = 60_000L

    @BeforeEach
    fun setup() {
        stored = ""
        whenever(preferences.get(StringNonKey.ActivityCurveHistory)).thenAnswer { stored }
        doAnswer { stored = it.getArgument(1); null }.whenever(preferences).put(eq(StringNonKey.ActivityCurveHistory), any<String>())
    }

    private fun history() = ActivityCurveHistoryImpl(preferences)

    @Test
    fun nothingWithoutRecords() {
        assertThat(history().entries(0, Long.MAX_VALUE)).isEmpty()
    }

    @Test
    fun keepsTheLastRunOfEachFiveMinutesRoundedToAHundredth() {
        val h = history()
        h.record(t0, 1.0, 1.0)
        h.record(t0 + min, 0.912, 0.996)                               // the same 5 minutes: takes the place of the first
        h.record(t0 + 5 * min, 0.85, 0.94)
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(
            Entry(t0 + min, 0.91, 1.0),
            Entry(t0 + 5 * min, 0.85, 0.94)
        ).inOrder()
    }

    @Test
    fun aStretchOfTheSameValuesKeepsItsFirstAndLastEntry() {
        val h = history()
        h.record(t0, 0.2, 0.9)
        for (i in 1..12) h.record(t0 + i * 5 * min, 1.0, 1.0)         // an hour of no activity
        h.record(t0 + 13 * 5 * min, 0.95, 0.95)
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(
            Entry(t0, 0.2, 0.9),
            Entry(t0 + 5 * min, 1.0, 1.0),
            Entry(t0 + 12 * 5 * min, 1.0, 1.0),
            Entry(t0 + 13 * 5 * min, 0.95, 0.95)
        ).inOrder()
    }

    @Test
    fun survivesARestartAndIgnoresOlderAndBadRecords() {
        history().apply {
            record(t0, 0.6, 0.9)
            record(t0 + 5 * min, 0.9, 0.9)
            record(t0 + 2 * min, 0.1, 0.1)                              // older than what is recorded
            record(t0 + 6 * min, Double.NaN, 1.0)
            record(t0 + 6 * min, -0.1, 1.0)
        }
        assertThat(history().entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0, 0.6, 0.9), Entry(t0 + 5 * min, 0.9, 0.9)).inOrder()
        stored = "x;1,2;$t0,0.5,0.5;${t0 - min},0.4,0.4;${t0 + min},NaN,1"
        assertThat(history().entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0, 0.5, 0.5))
    }

    @Test
    fun readsTheFirstVersionsEntriesWithoutTheirRatio() {
        stored = "$t0,0.7,0.6,0.9;${t0 + 5 * min},1.0,0.8,0.95"            // time,applied,fast,late
        assertThat(history().entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0, 0.6, 0.9), Entry(t0 + 5 * min, 0.8, 0.95)).inOrder()
    }

    @Test
    fun readsAWindowWithTheEntryBeforeItAndKeepsADay() {
        val h = history()
        for (i in 0..300) h.record(t0 + i * 5 * min, if (i % 2 == 0) 0.5 else 0.6, 0.9)  // 25 hours of changing values
        val now = t0 + 300 * 5 * min
        val window = h.entries(now - 60 * min, now)
        assertThat(window.first().time).isEqualTo(now - 65 * min)
        assertThat(window.last().time).isEqualTo(now)
        assertThat(window).hasSize(14)
        // a day and the entry before it are kept
        val all = h.entries(0, Long.MAX_VALUE)
        assertThat(all.first().time).isEqualTo(now - ActivityCurveHistoryImpl.KEEP_MS - 5 * min)
        assertThat(all).hasSize(24 * 12 + 2)
    }
}
