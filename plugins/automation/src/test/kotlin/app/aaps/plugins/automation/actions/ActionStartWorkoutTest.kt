package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.keys.StringNonKey
import app.aaps.plugins.automation.R
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert
import java.text.DecimalFormat

class ActionStartWorkoutTest : ActionsTestBase() {

    private lateinit var sut: ActionStartWorkout

    @BeforeEach
    fun setup() {
        whenever(rh.gs(R.string.start_workout)).thenReturn("Start workout")
        whenever(rh.gs(eq(R.string.start_workout_description), any(), any())).thenReturn("Start workout: intensity 1.0, ends after 90 min")
        whenever(rh.gs(eq(R.string.workout_until), any())).thenReturn("Workout until later")
        sut = ActionStartWorkout(injector)
    }

    @Test fun friendlyNameTest() {
        assertThat(sut.friendlyName()).isEqualTo(R.string.start_workout)
    }

    @Test fun shortDescriptionTest() {
        assertThat(sut.shortDescription()).isEqualTo("Start workout: intensity 1.0, ends after 90 min")
        verify(rh).gs(R.string.start_workout_description, DecimalFormat("0.0").format(1.0), 90)
    }

    @Test fun iconTest() {
        assertThat(sut.icon()).isEqualTo(app.aaps.core.objects.R.drawable.ic_cp_exercise_24dp)
    }

    @Test fun theDefaultIsAVigorousWorkoutOf90Minutes() {
        assertThat(sut.intensity.value).isEqualTo(ActivityWorkout.DEFAULT_INTENSITY)
        assertThat(sut.intensity.value).isEqualTo(1.0)
        assertThat(sut.duration.getMinutes()).isEqualTo(90)
    }

    @Test fun doActionStoresAWorkoutFromNow() {
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn("")
        sut.intensity.value = 0.8
        sut.duration.setMinutes(60)
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
                assertThat(result.comment).isEqualTo("Workout until later")
            }
        })
        verify(preferences).put(StringNonKey.ActivityWorkout, ActivityWorkout(now, now + 60 * 60_000L, 0.8).encode())
    }

    @Test fun aWorkoutRunningIsEndedNowAndKeptWithTheNewOne() {
        val earlier = ActivityWorkout(now - 3 * 60 * 60_000L, now - 2 * 60 * 60_000L, 1.4)
        val running = ActivityWorkout(now - 30 * 60_000L, now + 60 * 60_000L, 1.0)
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkouts(listOf(earlier, running)).encode())
        sut.intensity.value = 1.5
        sut.duration.setMinutes(45)
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
            }
        })
        val expected = ActivityWorkouts(listOf(earlier, running.copy(end = now), ActivityWorkout(now, now + 45 * 60_000L, 1.5)))
        verify(preferences).put(StringNonKey.ActivityWorkout, expected.encode())
    }

    @Test fun hasDialogTest() {
        assertThat(sut.hasDialog()).isTrue()
    }

    @Test fun toJSONTest() {
        sut.intensity.value = 1.2
        sut.duration.setMinutes(120)
        JSONAssert.assertEquals("""{"data":{"intensity":1.2,"durationInMinutes":120},"type":"ActionStartWorkout"}""", sut.toJSON(), true)
    }

    @Test fun fromJSONTest() {
        sut.fromJSON("""{"intensity":0.6,"durationInMinutes":45}""")
        assertThat(sut.intensity.value).isEqualTo(0.6)
        assertThat(sut.duration.getMinutes()).isEqualTo(45)
        // as the automation plugin restores it from what it stored
        val restored = sut.instantiate(JSONObject(sut.toJSON())) as ActionStartWorkout
        assertThat(restored.intensity.value).isEqualTo(0.6)
        assertThat(restored.duration.getMinutes()).isEqualTo(45)
    }

    @Test fun isValidTest() {
        assertThat(sut.isValid()).isTrue()
        sut.intensity.value = 0.0
        assertThat(sut.isValid()).isFalse()
    }
}
