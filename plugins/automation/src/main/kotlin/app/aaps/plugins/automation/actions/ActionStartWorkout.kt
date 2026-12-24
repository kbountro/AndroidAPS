package app.aaps.plugins.automation.actions

import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputDouble
import app.aaps.plugins.automation.elements.InputDuration
import app.aaps.plugins.automation.elements.LabelWithElement
import app.aaps.plugins.automation.elements.LayoutBuilder
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import java.text.DecimalFormat
import javax.inject.Inject

/**
 * Starts a workout for the AutoISF activity curve ([ActivityWorkout]): from now on the curve counts every minute at
 * [intensity] at least, until [ActionEndWorkout] or, at the latest, after [duration]. Above 1.2 the workout counts as
 * hard: adrenaline then holds glucose up during it, and the muscle's uptake cuts the basal rate after it instead. A
 * workout already running is ended now: what the curve has counted of it stays, and so does the workout, with the
 * others of the last two days, which can be changed afterwards (Treatments, Workouts).
 */
class ActionStartWorkout(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dateUtil: DateUtil

    var intensity = InputDouble(ActivityWorkout.DEFAULT_INTENSITY, 0.1, ActivityWorkout.MAX_INTENSITY, 0.1, DecimalFormat("0.0"))
    var duration = InputDuration(ActivityWorkout.DEFAULT_MINUTES, InputDuration.TimeUnit.MINUTES)

    override fun friendlyName(): Int = R.string.start_workout
    override fun shortDescription(): String = rh.gs(R.string.start_workout_description, DecimalFormat("0.0").format(intensity.value), duration.getMinutes())
    @DrawableRes override fun icon(): Int = app.aaps.core.objects.R.drawable.ic_cp_exercise_24dp

    override fun doAction(callback: Callback) {
        val now = dateUtil.now()
        val end = now + duration.getMinutes() * 60_000L
        val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)).started(now, end, intensity.value)
        preferences.put(StringNonKey.ActivityWorkout, workouts.encode())
        callback.result(pumpEnactResultProvider.get().success(true).comment(rh.gs(R.string.workout_until, dateUtil.timeString(end)))).run()
    }

    override fun hasDialog(): Boolean = true

    override fun generateDialog(root: LinearLayout) {
        LayoutBuilder()
            .add(LabelWithElement(rh, rh.gs(R.string.workout_intensity), "", intensity))
            .add(LabelWithElement(rh, rh.gs(R.string.workout_ends_after), "", duration))
            .build(root)
    }

    override fun toJSON(): String {
        val data = JSONObject()
            .put("intensity", intensity.value)
            .put("durationInMinutes", duration.getMinutes())
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        intensity.value = JsonHelper.safeGetDouble(o, "intensity", ActivityWorkout.DEFAULT_INTENSITY)
        duration.setMinutes(JsonHelper.safeGetInt(o, "durationInMinutes", ActivityWorkout.DEFAULT_MINUTES))
        return this
    }

    override fun isValid(): Boolean = intensity.value > 0.0 && intensity.value <= ActivityWorkout.MAX_INTENSITY && duration.getMinutes() > 0
}
