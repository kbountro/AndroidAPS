package app.aaps.plugins.main.profile

import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.aps.SickDays.SickDay
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.StringNonKey
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Calendar

class SickDaySwitchTest : TestBaseWithProfile() {

    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var aps: APS

    private val hour = 3_600_000L
    private var stored = ""
    private var percentage = SickDays.DEFAULT_PERCENTAGE
    private val recalculatedFrom = ArrayList<Long>()
    private lateinit var sut: SickDaySwitch

    @BeforeEach
    fun setup() {
        stored = ""
        percentage = SickDays.DEFAULT_PERCENTAGE
        whenever(preferences.get(StringNonKey.SickDays)).thenAnswer { stored }
        doAnswer { stored = it.getArgument(1); null }.whenever(preferences).put(eq(StringNonKey.SickDays), any<String>())
        whenever(preferences.get(IntNonKey.SickDayPercentage)).thenAnswer { percentage }
        doAnswer { percentage = it.getArgument(1); null }.whenever(preferences).put(eq(IntNonKey.SickDayPercentage), any<Int>())
        whenever(activePlugin.activeAPS).thenReturn(aps)
        whenever(aps.supportsSickDays()).thenReturn(true)
        whenever(rh.gs(eq(app.aaps.core.ui.R.string.sick_day_since), any(), any())).thenReturn("Sick day on")
        recalculatedFrom.clear()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculatedFrom.add(it.oldDataTimestamp) }
        sut = SickDaySwitch(preferences, dateUtil, rxBus, uiInteraction, rh, activePlugin)
    }

    private fun at(time: Long) = whenever(dateUtil.now()).thenReturn(time)

    @Test
    fun switchedOnASickDayRunsFromNowUntilSwitchedOff() {
        percentage = 130
        assertThat(sut.switchOn()).isTrue()
        assertThat(SickDays.decode(stored).days).containsExactly(SickDay(now, SickDays.OPEN_END, 130))
        assertThat(sut.running()).isEqualTo(SickDay(now, SickDays.OPEN_END, 130))
        verify(uiInteraction).addNotification(Notification.SICK_DAY, "Sick day on", Notification.INFO)
        assertThat(recalculatedFrom).containsExactly(now)          // the insulin on board is worked out again from now
        // switched on again while it runs: nothing changes
        at(now + hour)
        sut.switchOn()
        assertThat(SickDays.decode(stored).days).hasSize(1)
        assertThat(recalculatedFrom).hasSize(1)
    }

    @Test
    fun switchedOffTheRunningSickDayEndsNow() {
        sut.switchOn()
        at(now + 5 * hour)
        sut.switchOff()
        assertThat(SickDays.decode(stored).days).containsExactly(SickDay(now, now + 5 * hour, 120))
        assertThat(sut.running()).isNull()
        verify(uiInteraction).dismissNotification(Notification.SICK_DAY)
        assertThat(recalculatedFrom).containsExactly(now, now + 5 * hour).inOrder()
        // switched off again: nothing to end
        sut.switchOff()
        assertThat(recalculatedFrom).hasSize(2)
    }

    @Test
    fun aNewPercentageIsKeptAndWhileOneRunsASickDayAtItFollows() {
        // off: kept for the next one only; out of the range, left out
        sut.changePercentage(140)
        sut.changePercentage(300)
        sut.changePercentage(40)
        assertThat(sut.percentage).isEqualTo(140)
        assertThat(stored).isEmpty()
        // on, then raised after 6 hours: a sick day at it follows, one sick period
        sut.switchOn()
        at(now + 6 * hour)
        sut.changePercentage(150)
        val days = SickDays.decode(stored)
        assertThat(days.days).containsExactly(SickDay(now, now + 6 * hour, 140), SickDay(now + 6 * hour, SickDays.OPEN_END, 150)).inOrder()
        assertThat(sut.runningSince()).isEqualTo(now)
        // the same percentage again: nothing changes
        sut.changePercentage(150)
        assertThat(SickDays.decode(stored)).isEqualTo(days)
    }

    @Test
    fun theRunningSickPeriodCanBeMovedToHaveStartedEarlier() {
        sut.switchOn()
        recalculatedFrom.clear()
        // sick since 7 hours before it was switched on
        sut.changeSince(now - 7 * hour)
        assertThat(sut.runningSince()).isEqualTo(now - 7 * hour)
        assertThat(SickDays.decode(stored).days).containsExactly(SickDay(now - 7 * hour, SickDays.OPEN_END, 120))
        // the insulin on board and what depends on it are worked out again from the new start, and the notice says it
        assertThat(recalculatedFrom).containsExactly(now - 7 * hour)
        verify(uiInteraction, times(2)).addNotification(Notification.SICK_DAY, "Sick day on", Notification.INFO)
        // moved later again: from the earlier, old start
        sut.changeSince(now - 2 * hour)
        assertThat(recalculatedFrom).containsExactly(now - 7 * hour, now - 7 * hour).inOrder()
        // a day back at most; the same start again changes nothing
        sut.changeSince(now - 30 * hour)
        assertThat(sut.runningSince()).isEqualTo(now - 24 * hour)
        assertThat(sut.earliestSince()).isEqualTo(now - 24 * hour)
        val recalculations = recalculatedFrom.size
        sut.changeSince(now - 30 * hour)
        assertThat(recalculatedFrom).hasSize(recalculations)
    }

    @Test
    fun withNoSickDayRunningThereIsNothingToMove() {
        sut.changeSince(now - hour)
        assertThat(stored).isEmpty()
        assertThat(sut.earliestSince()).isNull()
        assertThat(recalculatedFrom).isEmpty()
    }

    @Test
    fun aClockTimeIsTheLastTimeTheClockShowedIt() {
        val clock = Calendar.getInstance().apply { timeInMillis = now }
        val hourNow = clock.get(Calendar.HOUR_OF_DAY)
        val minuteNow = clock.get(Calendar.MINUTE)
        // an hour earlier on the clock: about an hour ago
        val earlier = SickDaySwitch.lastAt(now, (hourNow + 23) % 24, minuteNow)
        assertThat(now - earlier).isAtLeast(hour)
        assertThat(now - earlier).isLessThan(hour + 60_000L)
        // an hour later on the clock: yesterday, about 23 hours ago
        val later = SickDaySwitch.lastAt(now, (hourNow + 1) % 24, minuteNow)
        assertThat(now - later).isAtLeast(23 * hour)
        assertThat(now - later).isLessThan(23 * hour + 60_000L)
        assertThat(Calendar.getInstance().apply { timeInMillis = later }.get(Calendar.HOUR_OF_DAY)).isEqualTo((hourNow + 1) % 24)
    }

    @Test
    fun withAnApsThatDoesNotApplySickDaysNoneStarts() {
        whenever(aps.supportsSickDays()).thenReturn(false)
        assertThat(sut.available()).isFalse()
        assertThat(sut.switchOn()).isFalse()
        assertThat(stored).isEmpty()
        verify(uiInteraction, never()).addNotification(any(), any(), any())
        assertThat(recalculatedFrom).isEmpty()
    }
}
