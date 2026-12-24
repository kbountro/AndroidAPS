package app.aaps.plugins.automation.actions

import androidx.annotation.DrawableRes
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import javax.inject.Inject

/**
 * Ends the workout [ActionStartWorkout] started, now: the activity curve then counts the steps alone again. The workout
 * stays with the others of the last two days, which can be changed afterwards (Treatments, Workouts).
 */
class ActionEndWorkout(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dateUtil: DateUtil

    override fun friendlyName(): Int = R.string.end_workout
    override fun shortDescription(): String = rh.gs(R.string.end_workout)
    @DrawableRes override fun icon(): Int = R.drawable.ic_stop_24dp

    override fun doAction(callback: Callback) {
        val now = dateUtil.now()
        val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)).ended(now)
        if (workouts == null) {
            callback.result(pumpEnactResultProvider.get().success(false).comment(R.string.no_workout_running)).run()
            return
        }
        preferences.put(StringNonKey.ActivityWorkout, workouts.encode())
        callback.result(pumpEnactResultProvider.get().success(true).comment(R.string.workout_ended)).run()
    }

    override fun isValid(): Boolean = true
}
