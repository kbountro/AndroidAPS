package app.aaps.core.interfaces.aps

import app.aaps.core.interfaces.aps.ActivityWorkouts.Refusal
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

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
    fun aWorkoutCanBeRemoved() {
        assertThat(list.removed(noon)!!.workouts).containsExactly(morning, running).inOrder()
        assertThat(list.removed(noon.copy(intensity = 1.0))).isNull()
    }
}
