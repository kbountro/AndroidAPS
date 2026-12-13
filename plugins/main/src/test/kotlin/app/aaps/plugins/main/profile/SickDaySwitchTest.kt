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
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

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
    fun withAnApsThatDoesNotApplySickDaysNoneStarts() {
        whenever(aps.supportsSickDays()).thenReturn(false)
        assertThat(sut.available()).isFalse()
        assertThat(sut.switchOn()).isFalse()
        assertThat(stored).isEmpty()
        verify(uiInteraction, never()).addNotification(any(), any(), any())
        assertThat(recalculatedFrom).isEmpty()
    }
}
