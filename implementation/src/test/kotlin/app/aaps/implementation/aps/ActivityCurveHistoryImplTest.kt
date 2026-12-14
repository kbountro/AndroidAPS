package app.aaps.implementation.aps

import app.aaps.core.interfaces.aps.ActivityCurveHistory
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
        h.record(t0, 1.0)
        h.record(t0 + min, 0.912)                                       // the same 5 minutes: takes the place of the first
        h.record(t0 + 5 * min, 0.85)
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0 + min, 0.91), Entry(t0 + 5 * min, 0.85)).inOrder()
    }

    @Test
    fun aStretchOfTheSameRatioKeepsItsFirstAndLastEntry() {
        val h = history()
        h.record(t0, 0.9)
        for (i in 1..12) h.record(t0 + i * 5 * min, 1.0)                // an hour of no activity
        h.record(t0 + 13 * 5 * min, 0.95)
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(
            Entry(t0, 0.9),
            Entry(t0 + 5 * min, 1.0),
            Entry(t0 + 12 * 5 * min, 1.0),
            Entry(t0 + 13 * 5 * min, 0.95)
        ).inOrder()
    }

    @Test
    fun survivesARestartAndIgnoresOlderAndBadRecords() {
        history().apply {
            record(t0, 0.9)
            record(t0 + 5 * min, 0.8)
            record(t0 + 2 * min, 0.1)                                   // older than what is recorded
            record(t0 + 6 * min, Double.NaN)
            record(t0 + 6 * min, 0.0)
            record(t0 + 6 * min, -0.1)
        }
        assertThat(history().entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0, 0.9), Entry(t0 + 5 * min, 0.8)).inOrder()
        stored = "x;1;$t0,0.5;${t0 - min},0.4;${t0 + min},NaN;${t0 + 2 * min},0"
        assertThat(history().entries(0, Long.MAX_VALUE)).containsExactly(Entry(t0, 0.5))
    }

    @Test
    fun dropsTheEntriesOfTheVersionsThatKeptTheCurvesParts() {
        // time,effort,recovery and, before that, time,applied,fast,late: no ISF ratios
        stored = "$t0,0.6,0.9;${t0 + 5 * min},1.0,0.8,0.95"
        val h = history()
        assertThat(h.entries(0, Long.MAX_VALUE)).isEmpty()
        h.record(t0 + 10 * min, 0.9)
        assertThat(stored).isEqualTo("${t0 + 10 * min},0.9")
    }

    @Test
    fun earlierEntriesFillOnlyTheTimeBeforeTheFirstRecordedOne() {
        val h = history()
        h.record(t0 + 60 * min, 0.8)
        h.record(t0 + 65 * min, 0.85)
        // worked out for the 90 minutes from t0, overlapping what the loop recorded
        h.addEarlier(List(19) { i -> Entry(t0 + i * 5 * min, if (i in 4..6) 0.723 else 1.0) })
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(
            Entry(t0, 1.0),                                             // each stretch: its first and last entry
            Entry(t0 + 15 * min, 1.0),
            Entry(t0 + 20 * min, 0.72),
            Entry(t0 + 30 * min, 0.72),
            Entry(t0 + 35 * min, 1.0),
            Entry(t0 + 55 * min, 1.0),
            Entry(t0 + 60 * min, 0.8),                                  // what the loop recorded stays
            Entry(t0 + 65 * min, 0.85)
        ).inOrder()
        // what is there already is not added a second time, and all of it survives a restart
        val before = h.entries(0, Long.MAX_VALUE)
        h.addEarlier(listOf(Entry(t0 + 10 * min, 0.1)))
        assertThat(history().entries(0, Long.MAX_VALUE)).isEqualTo(before)
    }

    @Test
    fun earlierEntriesFillAnEmptyHistoryAndTheLoopCarriesOn() {
        val h = history()
        h.addEarlier(listOf(Entry(t0, 0.95), Entry(t0 + 5 * min, 0.96)))
        h.record(t0 + 7 * min, 0.97)
        h.record(t0 + 10 * min, 0.98)
        assertThat(h.entries(0, Long.MAX_VALUE)).containsExactly(
            Entry(t0, 0.95),
            Entry(t0 + 5 * min, 0.96),
            Entry(t0 + 7 * min, 0.97),
            Entry(t0 + 10 * min, 0.98)
        ).inOrder()
    }

    @Test
    fun aReplacementTakesOverFromItsFirstEntryAndWhatIsBeforeStays() {
        val h = history()
        h.record(t0, 0.9)
        for (i in 1..6) h.record(t0 + i * 5 * min, 0.95)               // 0.95 from t0 + 5 minutes, the last run still open
        h.replace(listOf(Entry(t0 + 20 * min, 0.874), Entry(t0 + 21 * min, 0.88), Entry(t0 + 25 * min, 0.9), Entry(t0 + 30 * min, 0.92)))
        val replaced = listOf(
            Entry(t0, 0.9),
            Entry(t0 + 5 * min, 0.95),
            Entry(t0 + 20 * min - 1, 0.95),                             // the stretch of 0.95 holds up to the first new entry
            Entry(t0 + 21 * min, 0.88),                                 // the last of each 5 minutes, rounded, as recorded
            Entry(t0 + 25 * min, 0.9),
            Entry(t0 + 30 * min, 0.92)
        )
        assertThat(h.entries(0, Long.MAX_VALUE)).isEqualTo(replaced)
        assertThat(history().entries(0, Long.MAX_VALUE)).isEqualTo(replaced)
        // the loop carries on: a later run in the same 5 minutes takes the place of the last new entry
        h.record(t0 + 32 * min, 0.93)
        assertThat(h.entries(0, Long.MAX_VALUE)).isEqualTo(replaced.dropLast(1) + Entry(t0 + 32 * min, 0.93))
    }

    @Test
    fun aReplacementFromBeforeEverythingTakesItAllAndLeavesOutBadEntries() {
        val h = history()
        h.record(t0 + 10 * min, 0.8)
        h.replace(
            listOf(
                Entry(t0, 0.9), Entry(t0 + 5 * min, 0.6),
                Entry(t0 + 4 * min, 0.7),                               // older than the one before it
                Entry(t0 + 10 * min, Double.NaN),
                Entry(t0 + 15 * min, 1.0)
            )
        )
        val replaced = listOf(Entry(t0, 0.9), Entry(t0 + 5 * min, 0.6), Entry(t0 + 15 * min, 1.0))
        assertThat(h.entries(0, Long.MAX_VALUE)).isEqualTo(replaced)
        h.replace(emptyList())                                          // nothing to replace with: as it was
        assertThat(h.entries(0, Long.MAX_VALUE)).isEqualTo(replaced)
    }

    @Test
    fun readsAWindowWithTheEntryBeforeItAndKeepsTwoDays() {
        val h = history()
        for (i in 0..600) h.record(t0 + i * 5 * min, if (i % 2 == 0) 0.5 else 0.6)  // 50 hours of changing ratios
        val now = t0 + 600 * 5 * min
        val window = h.entries(now - 60 * min, now)
        assertThat(window.first().time).isEqualTo(now - 65 * min)
        assertThat(window.last().time).isEqualTo(now)
        assertThat(window).hasSize(14)
        // two days and the entry before them are kept, also when earlier entries arrive
        h.addEarlier(listOf(Entry(t0 - 5 * min, 0.3)))
        val all = h.entries(0, Long.MAX_VALUE)
        assertThat(all.first().time).isEqualTo(now - ActivityCurveHistory.KEEP_MS - 5 * min)
        assertThat(all).hasSize(48 * 12 + 2)
    }
}
