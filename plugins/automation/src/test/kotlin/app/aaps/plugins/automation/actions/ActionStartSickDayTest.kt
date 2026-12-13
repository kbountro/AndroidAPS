package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.keys.StringNonKey
import app.aaps.plugins.automation.R
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

class ActionStartSickDayTest : ActionsTestBase() {

    private lateinit var sut: ActionStartSickDay
    @Mock lateinit var aps: APS
    private val hour = 3_600_000L
    private val recalculatedFrom = ArrayList<Long>()

    @BeforeEach
    fun setup() {
        whenever(rh.gs(R.string.start_sick_day)).thenReturn("Start sick day")
        whenever(rh.gs(eq(R.string.start_sick_day_description), any(), any())).thenReturn("Start sick day: 120%, ends after 24 h")
        whenever(rh.gs(eq(app.aaps.core.ui.R.string.sick_day_until), any(), any())).thenReturn("Sick day until later")
        whenever(rh.gs(R.string.sick_days_need_autoisf)).thenReturn("Sick days need AutoISF as the APS")
        whenever(activePlugin.activeAPS).thenReturn(aps)
        whenever(aps.supportsSickDays()).thenReturn(true)
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn("")
        recalculatedFrom.clear()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculatedFrom.add(it.oldDataTimestamp) }
        sut = ActionStartSickDay(injector)
    }

    @Test fun friendlyNameTest() {
        assertThat(sut.friendlyName()).isEqualTo(R.string.start_sick_day)
    }

    @Test fun shortDescriptionTest() {
        assertThat(sut.shortDescription()).isEqualTo("Start sick day: 120%, ends after 24 h")
        verify(rh).gs(R.string.start_sick_day_description, 120, 24)
    }

    @Test fun iconTest() {
        assertThat(sut.icon()).isEqualTo(app.aaps.core.ui.R.drawable.ic_actions_profileswitch_24dp)
    }

    @Test fun theDefaultIs120PercentForADay() {
        assertThat(sut.percentage.value).isEqualTo(120.0)
        assertThat(sut.hours.value).isEqualTo(24.0)
    }

    @Test fun doActionStartsASickDayFromNowAndShowsIt() {
        sut.percentage.value = 130.0
        sut.hours.value = 36.0
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
                assertThat(result.comment).isEqualTo("Sick day until later")
            }
        })
        verify(preferences).put(StringNonKey.SickDays, SickDays.NONE.started(now, 130, 36 * 60).encode())
        verify(uiInteraction).addNotificationValidTo(Notification.SICK_DAY, now, "Sick day until later", Notification.INFO, now + 36 * hour)
        // the insulin on board and what depends on it are worked out again from now
        assertThat(recalculatedFrom).containsExactly(now)
    }

    @Test fun doActionWhileOneRunsEndsItNowAndFollowsIt() {
        val running = SickDays.NONE.started(now - 5 * hour, 130, 24 * 60)
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn(running.encode())
        sut.percentage.value = 150.0
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
            }
        })
        val stored = running.started(now, 150, 24 * 60)
        verify(preferences).put(StringNonKey.SickDays, stored.encode())
        assertThat(stored.periodStartAt(now)).isEqualTo(now - 5 * hour) // one sick period
    }

    @Test fun withAnApsThatDoesNotApplySickDaysNothingStarts() {
        whenever(aps.supportsSickDays()).thenReturn(false)
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isFalse()
                assertThat(result.comment).isEqualTo("Sick days need AutoISF as the APS")
            }
        })
        verify(preferences, never()).put(eq(StringNonKey.SickDays), any<String>())
        assertThat(recalculatedFrom).isEmpty()
    }

    @Test fun hasDialogTest() {
        assertThat(sut.hasDialog()).isTrue()
    }

    @Test fun toJSONTest() {
        sut.percentage.value = 140.0
        sut.hours.value = 48.0
        JSONAssert.assertEquals("""{"data":{"percentage":140,"durationInHours":48},"type":"ActionStartSickDay"}""", sut.toJSON(), true)
    }

    @Test fun fromJSONTest() {
        sut.fromJSON("""{"percentage":110,"durationInHours":12}""")
        assertThat(sut.percentage.value).isEqualTo(110.0)
        assertThat(sut.hours.value).isEqualTo(12.0)
        // as the automation plugin restores it from what it stored
        val restored = sut.instantiate(JSONObject(sut.toJSON())) as ActionStartSickDay
        assertThat(restored.percentage.value).isEqualTo(110.0)
        assertThat(restored.hours.value).isEqualTo(12.0)
    }

    @Test fun isValidTest() {
        assertThat(sut.isValid()).isTrue()
        sut.percentage.value = 40.0
        assertThat(sut.isValid()).isFalse()
        sut.percentage.value = 120.0
        sut.hours.value = 73.0
        assertThat(sut.isValid()).isFalse()
    }
}
