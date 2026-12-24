package app.aaps.ui.dialogs

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventActivityWorkoutsChanged
import app.aaps.core.keys.StringNonKey
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.HtmlHelper
import app.aaps.ui.R
import app.aaps.ui.databinding.DialogWorkoutBinding
import java.text.DecimalFormat
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Changes a workout marked for the activity curve (its start, duration and intensity) or removes it. Saving stores the
 * list and has the activity curve worked out again from the earlier of the old and the new start
 * ([EventActivityWorkoutsChanged]), and with it the activity graphs and the IOB.
 */
class WorkoutDialog : DialogFragmentWithDate() {

    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var rxBus: RxBus

    private var _binding: DialogWorkoutBinding? = null

    // This property is only valid between onCreateView and onDestroyView.
    private val binding get() = _binding!!

    /** The workout as it was when the dialog opened. */
    private val old: ActivityWorkout
        get() = requireArguments().let { ActivityWorkout(it.getLong(START), it.getLong(END), it.getDouble(INTENSITY)) }

    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putDouble("duration", binding.duration.value)
        savedInstanceState.putDouble("intensity", binding.intensity.value)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        onCreateViewGeneral()
        _binding = DialogWorkoutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val old = old
        if (savedInstanceState == null) {
            eventTimeOriginal = old.start
            updateDateTime(old.start)
        }
        binding.duration.setParams(
            savedInstanceState?.getDouble("duration") ?: minutes(old).toDouble(), 1.0, MAX_MINUTES, 5.0, false, binding.okcancel.ok
        )
        binding.intensity.setParams(
            savedInstanceState?.getDouble("intensity") ?: old.intensity,
            0.1, ActivityWorkout.MAX_INTENSITY, 0.1, DecimalFormat("0.0"), false, binding.okcancel.ok
        )
        binding.remove.setOnClickListener { remove() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun submit(): Boolean {
        if (_binding == null) return false
        val old = old
        val minutes = binding.duration.value.roundToLong()
        // What was left as it was keeps its exact value, so that OK on an untouched dialog changes nothing.
        val length = if (minutes == minutes(old)) old.end - old.start else minutes * 60_000L
        val intensity = binding.intensity.value.let { if (abs(it - old.intensity) < 0.05) old.intensity else it }
        val new = ActivityWorkout(eventTime, eventTime + length, intensity)
        if (new == old) return true
        val refusal = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)).refusal(old, new, dateUtil.now())
        if (refusal != null) {
            ToastUtils.warnToast(context, message(refusal))
            return false
        }
        val from = minOf(old.start, new.start)
        val lines = listOf(
            rh.gs(R.string.workout_edit_start) + ": " + dateUtil.dateAndTimeString(new.start),
            rh.gs(app.aaps.core.ui.R.string.duration) + ": " + rh.gs(app.aaps.core.ui.R.string.format_mins, minutes.toInt()),
            rh.gs(R.string.workout_edit_intensity) + ": " + DecimalFormat("0.0").format(new.intensity),
            "",
            rh.gs(R.string.workout_edit_reworked_from, dateUtil.dateAndTimeString(from))
        )
        activity?.let { activity ->
            OKDialog.showConfirmation(activity, rh.gs(R.string.workout_edit_title), HtmlHelper.fromHtml(lines.joinToString("<br/>")), {
                // The list may have changed since the dialog opened (a workout started by automation).
                val now = dateUtil.now()
                val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout))
                val changed = workouts.changed(old, new, now)
                if (changed == null) ToastUtils.warnToast(activity, message(workouts.refusal(old, new, now)))
                else store(changed, from)
            })
        }
        return true
    }

    private fun remove() {
        val old = old
        val activity = activity ?: return
        val message = rh.gs(R.string.workout_edit_remove_confirm, dateUtil.dateAndTimeString(old.start), minutes(old).toInt()) +
            "<br/><br/>" + rh.gs(R.string.workout_edit_reworked_from, dateUtil.dateAndTimeString(old.start))
        OKDialog.showConfirmation(activity, rh.gs(R.string.workout_edit_title), HtmlHelper.fromHtml(message), {
            val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)).removed(old)
            if (workouts == null) ToastUtils.warnToast(activity, message(ActivityWorkouts.Refusal.NOT_FOUND))
            else store(workouts, old.start)
            if (isAdded) dismissAllowingStateLoss()
        })
    }

    /** Stores [workouts] and has the activity curve worked out again from [from] on. */
    private fun store(workouts: ActivityWorkouts, from: Long) {
        preferences.put(StringNonKey.ActivityWorkout, workouts.encode())
        aapsLogger.debug(LTag.UI, "Workouts changed from ${dateUtil.dateAndTimeString(from)} on: ${workouts.encode()}")
        rxBus.send(EventActivityWorkoutsChanged(from))
    }

    private fun message(refusal: ActivityWorkouts.Refusal?): String = when (refusal) {
        ActivityWorkouts.Refusal.INVALID         -> rh.gs(R.string.workout_edit_invalid, DecimalFormat("0.0").format(ActivityWorkout.MAX_INTENSITY))
        ActivityWorkouts.Refusal.IN_FUTURE       -> rh.gs(R.string.workout_edit_in_future)
        ActivityWorkouts.Refusal.TOO_OLD         -> rh.gs(R.string.workout_edit_too_old)
        ActivityWorkouts.Refusal.OVERLAPS        -> rh.gs(R.string.workout_edit_overlaps)
        ActivityWorkouts.Refusal.NOT_FOUND, null -> rh.gs(R.string.workout_edit_not_found)
    }

    companion object {

        private const val START = "start"
        private const val END = "end"
        private const val INTENSITY = "intensity"

        /** The longest a workout can be made, minutes: a day. */
        private const val MAX_MINUTES = 24 * 60.0

        /** How long [workout] lasts, in whole minutes. */
        fun minutes(workout: ActivityWorkout): Long = ((workout.end - workout.start) / 60_000.0).roundToLong()

        fun newInstance(workout: ActivityWorkout): WorkoutDialog = WorkoutDialog().apply {
            arguments = Bundle().apply {
                putLong(START, workout.start)
                putLong(END, workout.end)
                putDouble(INTENSITY, workout.intensity)
            }
        }
    }
}
