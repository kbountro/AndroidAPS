package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.keys.StringNonKey
import app.aaps.plugins.automation.R
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ActionEndSickDayTest : ActionsTestBase() {

    private lateinit var sut: ActionEndSickDay
    private val hour = 3_600_000L
    private val recalculatedFrom = ArrayList<Long>()

    @BeforeEach
    fun setup() {
        whenever(rh.gs(R.string.end_sick_day)).thenReturn("End sick day")
        whenever(rh.gs(R.string.sick_day_ended)).thenReturn("Sick day ended")
        whenever(rh.gs(R.string.no_sick_day_running)).thenReturn("No sick day running")
        recalculatedFrom.clear()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculatedFrom.add(it.oldDataTimestamp) }
        sut = ActionEndSickDay(injector)
    }

    @Test fun friendlyNameTest() {
        assertThat(sut.friendlyName()).isEqualTo(R.string.end_sick_day)
    }

    @Test fun shortDescriptionTest() {
        assertThat(sut.shortDescription()).isEqualTo("End sick day")
    }

    @Test fun iconTest() {
        assertThat(sut.icon()).isEqualTo(R.drawable.ic_stop_24dp)
    }

    @Test fun endsTheRunningSickDayNow() {
        val running = SickDays.NONE.started(now - 5 * hour, 130, 24 * 60)
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn(running.encode())
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
                assertThat(result.comment).isEqualTo("Sick day ended")
            }
        })
        verify(preferences).put(StringNonKey.SickDays, SickDays(listOf(SickDays.SickDay(now - 5 * hour, now, 130))).encode())
        verify(uiInteraction).dismissNotification(Notification.SICK_DAY)
        assertThat(recalculatedFrom).containsExactly(now)
    }

    @Test fun withNoSickDayRunningChangesNothing() {
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn(SickDays.NONE.started(now - 30 * hour, 130, 24 * 60).encode())
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isFalse()
                assertThat(result.comment).isEqualTo("No sick day running")
            }
        })
        verify(preferences, never()).put(eq(StringNonKey.SickDays), any<String>())
        assertThat(recalculatedFrom).isEmpty()
    }

    @Test fun isValidTest() {
        assertThat(sut.isValid()).isTrue()
    }
}
