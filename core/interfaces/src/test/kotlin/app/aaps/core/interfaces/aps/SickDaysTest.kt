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
    fun aSickDayRunsFromItsStartUntilSwitchedOff() {
        val days = SickDays.NONE.started(t0, 130)
        assertThat(days.days).containsExactly(SickDay(t0, SickDays.OPEN_END, 130))
        assertThat(days.factorAt(t0 - 1)).isEqualTo(1.0)
        assertThat(days.factorAt(t0)).isEqualTo(1.3)
        assertThat(days.factorAt(t0 + 1000 * hour)).isEqualTo(1.3)
        assertThat(days.periodStartAt(t0 + hour)).isEqualTo(t0)
    }

    @Test
    fun switchingOffEndsItNow() {
        val days = SickDays.NONE.started(t0, 130).ended(t0 + 5 * hour)!!
        assertThat(days.days).containsExactly(SickDay(t0, t0 + 5 * hour, 130))
        assertThat(days.factorAt(t0 + 4 * hour)).isEqualTo(1.3)              // it ran then
        assertThat(days.factorAt(t0 + 5 * hour)).isEqualTo(1.0)
        assertThat(days.ended(t0 + 6 * hour)).isNull()                        // none runs any more
        // one switched off at its very start leaves nothing
        assertThat(SickDays.NONE.started(t0, 130).ended(t0)!!.days).isEmpty()
    }

    @Test
    fun aNewPercentageFollowsTheRunningOneAndTheTwoMakeOnePeriod() {
        // switched on at 130%, raised to 150% after 6 hours
        val days = SickDays.NONE.started(t0, 130).started(t0 + 6 * hour, 150)
        assertThat(days.days).containsExactly(SickDay(t0, t0 + 6 * hour, 130), SickDay(t0 + 6 * hour, SickDays.OPEN_END, 150)).inOrder()
        assertThat(days.factorAt(t0 + 5 * hour)).isEqualTo(1.3)
        assertThat(days.factorAt(t0 + 7 * hour)).isEqualTo(1.5)
        // one sick period, from the first start on, as long as one follows the other with no time between
        assertThat(days.periodStartAt(t0 + 40 * hour)).isEqualTo(t0)
        // switched off, and on again an hour later: a new period
        val again = days.ended(t0 + 40 * hour)!!.started(t0 + 41 * hour, 120)
        assertThat(again.periodStartAt(t0 + 41 * hour)).isEqualTo(t0 + 41 * hour)
        assertThat(again.periodStartAt(t0 + 40 * hour)).isNull()
    }

    @Test
    fun aRunningSickPeriodCanBeMovedToHaveStartedEarlier() {
        // switched on 7 hours after the sickness began
        val now = t0 + 7 * hour
        val days = SickDays.NONE.started(now, 130)
        val moved = days.withPeriodStart(now, t0)!!
        assertThat(moved.days).containsExactly(SickDay(t0, SickDays.OPEN_END, 130))
        assertThat(moved.periodStartAt(now)).isEqualTo(t0)
        assertThat(moved.factorAt(t0 + hour)).isEqualTo(1.3)
        // a day back at most, and not after now
        assertThat(days.withPeriodStart(now, now - 30 * hour)!!.periodStartAt(now)).isEqualTo(now - SickDays.MAX_SINCE_MS)
        assertThat(days.withPeriodStart(now, now + hour)!!.periodStartAt(now)).isEqualTo(now)
        // none runs: nothing to move
        assertThat(SickDays.NONE.withPeriodStart(now, t0)).isNull()
        assertThat(SickDays.NONE.earliestPeriodStart(now)).isNull()
    }

    @Test
    fun aMovedStartStaysAfterTheSickDayBeforeItAndWithinItsFirstSickDay() {
        // one switched off 2 hours after t0, and on again 5 hours later
        val now = t0 + 7 * hour
        val days = SickDays.NONE.started(t0, 120).ended(t0 + 2 * hour)!!.started(now, 130)
        assertThat(days.earliestPeriodStart(now)).isEqualTo(t0 + 2 * hour)
        // moved back past it: held at its end, so that it follows it and the two make one period
        val moved = days.withPeriodStart(now, t0)!!
        assertThat(moved.days.last()).isEqualTo(SickDay(t0 + 2 * hour, SickDays.OPEN_END, 130))
        assertThat(moved.periodStartAt(now)).isEqualTo(t0)
        // a period whose percentage was changed: its first sick day moves, to no later than its own end
        val changed = SickDays.NONE.started(now, 130).started(now + hour, 150)
        val later = now + 2 * hour
        assertThat(changed.withPeriodStart(later, now - 3 * hour)!!.days.first()).isEqualTo(SickDay(now - 3 * hour, now + hour, 130))
        assertThat(changed.withPeriodStart(later, now + 90 * 60_000L)!!.days.first()).isEqualTo(SickDay(now + hour - 1, now + hour, 130))
    }

    @Test
    fun sickDaysEndedMoreThanTwoDaysAgoAreDropped() {
        val old = SickDays.NONE.started(t0, 130).ended(t0 + hour)!!
        assertThat(old.started(t0 + 50 * hour, 120).days).containsExactly(SickDay(t0 + 50 * hour, SickDays.OPEN_END, 120))
        // within two days of its end it stays
        assertThat(old.started(t0 + 49 * hour, 120).days).hasSize(2)
    }

    @Test
    fun roundTripsAndLeavesOutWhatIsNotWellFormed() {
        val days = SickDays.NONE.started(t0, 130).started(t0 + 6 * hour, 150)
        assertThat(SickDays.decode(days.encode())).isEqualTo(days)            // the open end too
        assertThat(SickDays.decode("")).isEqualTo(SickDays.NONE)
        assertThat(SickDays.decode(null)).isEqualTo(SickDays.NONE)
        // not three fields, not numbers, ending before it starts, no percentage, out of order
        val stored = "x;1,2;$t0,${t0 + hour},130;a,b,c;${t0 + 2 * hour},${t0 + hour},120;${t0 + 2 * hour},${t0 + 3 * hour},0;" +
            "${t0 - hour},$t0,110;${t0 + 2 * hour},${t0 + 3 * hour},140"
        assertThat(SickDays.decode(stored).days).containsExactly(SickDay(t0, t0 + hour, 130), SickDay(t0 + 2 * hour, t0 + 3 * hour, 140)).inOrder()
    }
}
