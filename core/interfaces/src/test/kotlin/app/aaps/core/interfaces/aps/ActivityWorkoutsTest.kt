package app.aaps.core.interfaces.aps

import app.aaps.core.interfaces.aps.ActivityWorkouts.Refusal
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ActivityWorkoutsTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val now = 1_700_000_000_000L
    private val morning = ActivityWorkout(now - 8 * hour, now - 7 * hour, 0.8)
    private val noon = ActivityWorkout(now - 4 * hour, now - 3 * hour, 1.4)
    private val running = ActivityWorkout(now - 30 * min, now + hour, 1.0)
    private val list = ActivityWorkouts(listOf(morning, noon, running))

    @Test
    fun theSingleWorkoutStoredBeforeTheListReadsAsAListOfOne() {
        assertThat(ActivityWorkouts.decode(noon.encode()).workouts).containsExactly(noon)
        assertThat(ActivityWorkouts.decode("").workouts).isEmpty()
        // one workout encodes as it did before the list
        assertThat(ActivityWorkouts(listOf(noon)).encode()).isEqualTo(noon.encode())
    }

    @Test
    fun readsBackWhatItStoresOldestFirstLeavingOutWhatIsMalformed() {
        assertThat(ActivityWorkouts.decode(list.encode())).isEqualTo(list)
        val stored = listOf(running.encode(), "x", "${now},${now - hour},1.0", morning.encode(), "1,2", noon.encode(), "${now},${now + hour},0")
        assertThat(ActivityWorkouts.decode(stored.joinToString(";")).workouts).containsExactly(morning, noon, running).inOrder()
    }

    @Test
    fun startingOneEndsTheRunningOneNowAndKeepsIt() {
        val started = list.started(now, now + 90 * min, 1.2)
        assertThat(started.workouts)
            .containsExactly(morning, noon, running.copy(end = now), ActivityWorkout(now, now + 90 * min, 1.2)).inOrder()
        assertThat(started.runningAt(now)).isEqualTo(ActivityWorkout(now, now + 90 * min, 1.2))
        // a workout that started this very moment and is replaced leaves nothing behind
        assertThat(ActivityWorkouts(listOf(ActivityWorkout(now, now + hour, 1.0))).started(now, now + hour, 1.5).workouts)
            .containsExactly(ActivityWorkout(now, now + hour, 1.5))
    }

    @Test
    fun endingOneEndsItNowAndOnlyIfOneRuns() {
        assertThat(list.ended(now)!!.workouts).containsExactly(morning, noon, running.copy(end = now)).inOrder()
        assertThat(ActivityWorkouts(listOf(morning, noon)).ended(now)).isNull()
        assertThat(ActivityWorkouts(emptyList()).ended(now)).isNull()
    }

    @Test
    fun keepsTwoDays() {
        val old = ActivityWorkout(now - ActivityWorkouts.KEEP_MS - 2 * hour, now - ActivityWorkouts.KEEP_MS - hour, 1.0)
        val edge = ActivityWorkout(now - ActivityWorkouts.KEEP_MS - hour, now - ActivityWorkouts.KEEP_MS + min, 1.0)
        val withOld = ActivityWorkouts(listOf(old, edge) + list.workouts)
        assertThat(withOld.started(now, now + hour, 1.0).workouts).doesNotContain(old)
        assertThat(withOld.started(now, now + hour, 1.0).workouts).contains(edge)
        assertThat(withOld.ended(now)!!.workouts).doesNotContain(old)
        // the recent ones, newest first: those that ended within the two days
        assertThat(withOld.recent(now)).containsExactly(running, noon, morning, edge).inOrder()
    }

    @Test
    fun aWorkoutCanBeChangedWithinTheTwoDaysWithoutOverlappingAnother() {
        val longer = noon.copy(end = noon.end + 30 * min, intensity = 1.6)
        assertThat(list.refusal(noon, longer, now)).isNull()
        assertThat(list.changed(noon, longer, now)!!.workouts).containsExactly(morning, longer, running).inOrder()
        // moved before another, the list stays in order
        val earlier = noon.copy(start = now - 10 * hour, end = now - 9 * hour)
        assertThat(list.changed(noon, earlier, now)!!.workouts).containsExactly(earlier, morning, running).inOrder()
        // the running one may still end ahead; one ending where the next starts overlaps nothing
        assertThat(list.refusal(running, running.copy(end = now + 2 * hour), now)).isNull()
        assertThat(list.refusal(morning, morning.copy(end = noon.start), now)).isNull()
    }

    @Test
    fun refusesWhatTheCurveCannotCount() {
        val other = ActivityWorkout(now - 20 * hour, now - 19 * hour, 1.0)
        assertThat(list.refusal(other, other.copy(intensity = 1.2), now)).isEqualTo(Refusal.NOT_FOUND)
        assertThat(list.changed(other, other.copy(intensity = 1.2), now)).isNull()
        assertThat(list.refusal(noon, noon.copy(end = noon.start), now)).isEqualTo(Refusal.INVALID)
        assertThat(list.refusal(noon, noon.copy(intensity = 0.0), now)).isEqualTo(Refusal.INVALID)
        assertThat(list.refusal(noon, noon.copy(intensity = ActivityWorkout.MAX_INTENSITY + 0.1), now)).isEqualTo(Refusal.INVALID)
        assertThat(list.refusal(running, running.copy(start = now + min), now)).isEqualTo(Refusal.IN_FUTURE)
        val tooOld = noon.copy(start = now - ActivityWorkouts.KEEP_MS - min)
        assertThat(list.refusal(noon, tooOld, now)).isEqualTo(Refusal.TOO_OLD)
        assertThat(list.refusal(noon, noon.copy(end = running.start + min), now)).isEqualTo(Refusal.OVERLAPS)
        assertThat(list.refusal(noon, noon.copy(start = morning.end - min), now)).isEqualTo(Refusal.OVERLAPS)
        assertThat(list.changed(noon, noon.copy(start = morning.end - min), now)).isNull()
    }

    @Test
    fun aWorkoutForgottenAtTheTimeCanBeAdded() {
        val forgotten = ActivityWorkout(now - 6 * hour, now - 5 * hour, 1.2)
        assertThat(list.refusal(null, forgotten, now)).isNull()
        assertThat(list.added(forgotten, now)!!.workouts).containsExactly(morning, forgotten, noon, running).inOrder()
        // one still going on, whose start was not pressed: it runs from where it was put
        val goingOn = ActivityWorkout(now - 20 * min, now + hour, 1.0)
        val withGoingOn = ActivityWorkouts(listOf(morning, noon)).added(goingOn, now)!!
        assertThat(withGoingOn.runningAt(now)).isEqualTo(goingOn)
        // what the curve cannot count is refused as for a change, and there is nothing it could not find
        assertThat(list.refusal(null, forgotten.copy(intensity = 0.0), now)).isEqualTo(Refusal.INVALID)
        assertThat(list.refusal(null, ActivityWorkout(now + min, now + hour, 1.0), now)).isEqualTo(Refusal.IN_FUTURE)
        assertThat(list.refusal(null, forgotten.copy(start = now - ActivityWorkouts.KEEP_MS - min), now)).isEqualTo(Refusal.TOO_OLD)
        assertThat(list.refusal(null, forgotten.copy(end = noon.start + min), now)).isEqualTo(Refusal.OVERLAPS)
        assertThat(list.added(forgotten.copy(end = noon.start + min), now)).isNull()
        assertThat(list.added(noon, now)).isNull()                                  // nor twice the same
        assertThat(list.added(goingOn, now)).isNull()                               // nor beside the one running
    }

    @Test
    fun oneListedThatStartedBeforeTheTwoDaysCanStillBeChangedButNotMovedBack() {
        val edge = ActivityWorkout(now - ActivityWorkouts.KEEP_MS - hour, now - ActivityWorkouts.KEEP_MS + hour, 1.0)
        val withEdge = ActivityWorkouts(listOf(edge) + list.workouts)
        assertThat(withEdge.recent(now)).contains(edge)
        // its intensity, its end, a later start: the curve works out again what it still keeps of it
        assertThat(withEdge.refusal(edge, edge.copy(intensity = 1.4), now)).isNull()
        assertThat(withEdge.changed(edge, edge.copy(intensity = 1.4), now)!!.workouts.first()).isEqualTo(edge.copy(intensity = 1.4))
        assertThat(withEdge.refusal(edge, edge.copy(end = edge.end + hour), now)).isNull()
        assertThat(withEdge.refusal(edge, edge.copy(start = edge.start + 30 * min), now)).isNull()
        // but it is not moved further back, nor is one added there
        assertThat(withEdge.refusal(edge, edge.copy(start = edge.start - min), now)).isEqualTo(Refusal.TOO_OLD)
        assertThat(withEdge.refusal(null, ActivityWorkout(edge.start - 2 * hour, edge.start - hour, 1.0), now)).isEqualTo(Refusal.TOO_OLD)
    }

    @Test
    fun updateStoresWhatTheChangeGivesAndNothingIfItGivesNone() {
        var stored = list.encode()
        val preferences: Preferences = mock()
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenAnswer { stored }
        assertThat(ActivityWorkouts.update(preferences) { it.removed(ActivityWorkout(now - 20 * hour, now - 19 * hour, 1.0)) }).isNull()
        verify(preferences, never()).put(eq(StringNonKey.ActivityWorkout), any<String>())
        doAnswer { stored = it.getArgument(1); Unit }.whenever(preferences).put(eq(StringNonKey.ActivityWorkout), any<String>())
        assertThat(ActivityWorkouts.update(preferences) { it.removed(noon) }!!.workouts).containsExactly(morning, running).inOrder()
        assertThat(ActivityWorkouts.decode(stored).workouts).containsExactly(morning, running).inOrder()
    }

    @Test
    fun changesMadeAtTheSameTimeDoNotWriteOverEachOther() {
        // the automation's actions and the Workouts tab, each adding workouts of its own to the stored list at once
        var stored = ""
        val preferences: Preferences = mock()
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenAnswer { stored }
        doAnswer { stored = it.getArgument(1); Unit }.whenever(preferences).put(eq(StringNonKey.ActivityWorkout), any<String>())
        val each = 300
        val threads = (0..1).map { t ->
            Thread {
                for (i in 0 until each) {
                    val start = now - (2 * i + t + 1) * min
                    ActivityWorkouts.update(preferences) { ActivityWorkouts(it.workouts + ActivityWorkout(start, start + min / 2, 1.0)) }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertThat(ActivityWorkouts.decode(stored).workouts).hasSize(2 * each)
    }

    @Test
    fun aWorkoutCanBeRemoved() {
        assertThat(list.removed(noon)!!.workouts).containsExactly(morning, running).inOrder()
        assertThat(list.removed(noon.copy(intensity = 1.0))).isNull()
    }
}
