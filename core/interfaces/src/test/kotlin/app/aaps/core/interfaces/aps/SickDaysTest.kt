package app.aaps.core.interfaces.aps

import app.aaps.core.interfaces.aps.SickDays.SickDay
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SickDaysTest {

    private val hour = 3_600_000L
    private val t0 = 1_700_000_000_000L

    @Test
    fun noneRunsWithoutSickDays() {
        assertThat(SickDays.NONE.runningAt(t0)).isNull()
        assertThat(SickDays.NONE.factorAt(t0)).isEqualTo(1.0)
        assertThat(SickDays.NONE.periodStartAt(t0)).isNull()
        assertThat(SickDays.NONE.ended(t0)).isNull()
    }

    @Test
    fun aSickDayRunsFromItsStartUntilItsEnd() {
        val days = SickDays.NONE.started(t0, 130, 24 * 60)
        assertThat(days.days).containsExactly(SickDay(t0, t0 + 24 * hour, 130))
        assertThat(days.factorAt(t0 - 1)).isEqualTo(1.0)
        assertThat(days.factorAt(t0)).isEqualTo(1.3)
        assertThat(days.factorAt(t0 + 24 * hour - 1)).isEqualTo(1.3)
        assertThat(days.factorAt(t0 + 24 * hour)).isEqualTo(1.0)
        assertThat(days.periodStartAt(t0 + hour)).isEqualTo(t0)
    }

    @Test
    fun endingOneEndsItNow() {
        val days = SickDays.NONE.started(t0, 130, 24 * 60).ended(t0 + 5 * hour)!!
        assertThat(days.days).containsExactly(SickDay(t0, t0 + 5 * hour, 130))
        assertThat(days.factorAt(t0 + 4 * hour)).isEqualTo(1.3)              // it ran then
        assertThat(days.factorAt(t0 + 5 * hour)).isEqualTo(1.0)
        assertThat(days.ended(t0 + 6 * hour)).isNull()                        // none runs any more
        // one ended at its very start leaves nothing
        assertThat(SickDays.NONE.started(t0, 130, 60).ended(t0)!!.days).isEmpty()
    }

    @Test
    fun startingAgainEndsTheRunningOneAndTheTwoMakeOnePeriod() {
        // started at 130%, raised to 150% after 6 hours, extended at 150% after 30 hours
        val days = SickDays.NONE.started(t0, 130, 24 * 60).started(t0 + 6 * hour, 150, 24 * 60).started(t0 + 30 * hour, 150, 24 * 60)
        assertThat(days.days).containsExactly(
            SickDay(t0, t0 + 6 * hour, 130),
            SickDay(t0 + 6 * hour, t0 + 30 * hour, 150),
            SickDay(t0 + 30 * hour, t0 + 54 * hour, 150)
        ).inOrder()
        assertThat(days.factorAt(t0 + 5 * hour)).isEqualTo(1.3)
        assertThat(days.factorAt(t0 + 7 * hour)).isEqualTo(1.5)
        // one sick period, from the first start on, as long as one follows the other with no time between
        assertThat(days.periodStartAt(t0 + 40 * hour)).isEqualTo(t0)
        // ended, and started again an hour later: a new period
        val again = days.ended(t0 + 40 * hour)!!.started(t0 + 41 * hour, 120, 60)
        assertThat(again.periodStartAt(t0 + 41 * hour)).isEqualTo(t0 + 41 * hour)
        assertThat(again.periodStartAt(t0 + 40 * hour)).isNull()
    }

    @Test
    fun sickDaysEndedMoreThanTwoDaysAgoAreDropped() {
        val old = SickDays.NONE.started(t0, 130, 60)
        val days = old.started(t0 + 50 * hour, 120, 60)
        assertThat(days.days).containsExactly(SickDay(t0 + 50 * hour, t0 + 51 * hour, 120))
        // within two days of its end it stays
        assertThat(old.started(t0 + 49 * hour, 120, 60).days).hasSize(2)
    }

    @Test
    fun roundTripsAndLeavesOutWhatIsNotWellFormed() {
        val days = SickDays.NONE.started(t0, 130, 24 * 60).started(t0 + 6 * hour, 150, 24 * 60)
        assertThat(SickDays.decode(days.encode())).isEqualTo(days)
        assertThat(SickDays.decode("")).isEqualTo(SickDays.NONE)
        assertThat(SickDays.decode(null)).isEqualTo(SickDays.NONE)
        // not three fields, not numbers, ending before it starts, no percentage, out of order
        val stored = "x;1,2;$t0,${t0 + hour},130;a,b,c;${t0 + 2 * hour},${t0 + hour},120;${t0 + 2 * hour},${t0 + 3 * hour},0;" +
            "${t0 - hour},$t0,110;${t0 + 2 * hour},${t0 + 3 * hour},140"
        assertThat(SickDays.decode(stored).days).containsExactly(SickDay(t0, t0 + hour, 130), SickDay(t0 + 2 * hour, t0 + 3 * hour, 140)).inOrder()
    }
}
