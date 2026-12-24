package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.queue.Callback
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
import org.skyscreamer.jsonassert.JSONAssert

class ActionEndWorkoutTest : ActionsTestBase() {

    private lateinit var sut: ActionEndWorkout

    @BeforeEach
    fun setup() {
        whenever(rh.gs(R.string.end_workout)).thenReturn("End workout")
        whenever(rh.gs(R.string.workout_ended)).thenReturn("Workout ended")
        whenever(rh.gs(R.string.no_workout_running)).thenReturn("No workout running")
        sut = ActionEndWorkout(injector)
    }

    @Test fun friendlyNameTest() {
        assertThat(sut.friendlyName()).isEqualTo(R.string.end_workout)
    }

    @Test fun shortDescriptionTest() {
        assertThat(sut.shortDescription()).isEqualTo("End workout")
    }

    @Test fun iconTest() {
        assertThat(sut.icon()).isEqualTo(R.drawable.ic_stop_24dp)
    }

    @Test fun endsARunningWorkoutNow() {
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkout(now - 30 * 60_000L, now + 60 * 60_000L, 1.0).encode())
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
                assertThat(result.comment).isEqualTo("Workout ended")
            }
        })
        verify(preferences).put(StringNonKey.ActivityWorkout, ActivityWorkout(now - 30 * 60_000L, now, 1.0).encode())
    }

    @Test fun keepsTheWorkoutsBeforeTheOneItEnds() {
        val earlier = ActivityWorkout(now - 5 * 60 * 60_000L, now - 4 * 60 * 60_000L, 0.8)
        val running = ActivityWorkout(now - 30 * 60_000L, now + 60 * 60_000L, 1.0)
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkouts(listOf(earlier, running)).encode())
        sut.doAction(object : Callback() {
            override fun run() {
                assertThat(result.success).isTrue()
            }
        })
        verify(preferences).put(StringNonKey.ActivityWorkout, ActivityWorkouts(listOf(earlier, running.copy(end = now))).encode())
    }

    @Test fun withNoWorkoutRunningChangesNothing() {
        val callback = object : Callback() {
            override fun run() {
                assertThat(result.success).isFalse()
                assertThat(result.comment).isEqualTo("No workout running")
            }
        }
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn("")
        sut.doAction(callback)
        // one that has ended already
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkout(now - 120 * 60_000L, now - 30 * 60_000L, 1.0).encode())
        sut.doAction(callback)
        verify(preferences, never()).put(eq(StringNonKey.ActivityWorkout), any<String>())
    }

    @Test fun hasDialogTest() {
        assertThat(sut.hasDialog()).isFalse()
    }

    @Test fun toJSONTest() {
        JSONAssert.assertEquals("""{"type":"ActionEndWorkout"}""", sut.toJSON(), true)
    }
}
