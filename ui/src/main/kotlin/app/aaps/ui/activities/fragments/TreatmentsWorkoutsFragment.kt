package app.aaps.ui.activities.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventActivityWorkoutsChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.extensions.toVisibility
import app.aaps.ui.R
import app.aaps.ui.databinding.TreatmentsWorkoutItemBinding
import app.aaps.ui.databinding.TreatmentsWorkoutsFragmentBinding
import app.aaps.ui.dialogs.WorkoutDialog
import dagger.android.support.DaggerFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.text.DecimalFormat
import javax.inject.Inject

/**
 * The workouts marked for the activity curve that can still be changed ([ActivityWorkouts.recent]), newest first.
 * Tapping one opens [WorkoutDialog], which changes or removes it; the button above them opens it to add a workout
 * forgotten at the time.
 */
class TreatmentsWorkoutsFragment : DaggerFragment() {

    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var preferences: Preferences

    private var _binding: TreatmentsWorkoutsFragmentBinding? = null

    // This property is only valid between onCreateView and onDestroyView.
    private val binding get() = _binding!!
    private val disposable = CompositeDisposable()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        TreatmentsWorkoutsFragmentBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerview.setHasFixedSize(true)
        binding.recyclerview.layoutManager = LinearLayoutManager(view.context)
        binding.recyclerview.emptyView = binding.noRecordsText
        binding.recyclerview.loadingView = binding.progressBar
        binding.add.setOnClickListener { WorkoutDialog.newInstance(null).show(childFragmentManager, "WorkoutDialog") }
    }

    private fun swapAdapter() {
        val binding = _binding ?: return
        val now = dateUtil.now()
        val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)).recent(now)
        binding.recyclerview.swapAdapter(RecyclerViewAdapter(workouts, now), true)
    }

    override fun onResume() {
        super.onResume()
        swapAdapter()
        disposable += rxBus
            .toObservable(EventActivityWorkoutsChanged::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ swapAdapter() }, fabricPrivacy::logException)
    }

    override fun onPause() {
        super.onPause()
        disposable.clear()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding.recyclerview.adapter = null // avoid leaks
        _binding = null
    }

    private inner class RecyclerViewAdapter(private val workouts: List<ActivityWorkout>, private val now: Long) :
        RecyclerView.Adapter<RecyclerViewAdapter.WorkoutViewHolder>() {

        override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): WorkoutViewHolder =
            WorkoutViewHolder(LayoutInflater.from(viewGroup.context).inflate(R.layout.treatments_workout_item, viewGroup, false))

        override fun onBindViewHolder(holder: WorkoutViewHolder, position: Int) {
            val workout = workouts[position]
            val running = workout.isRunning(now)
            val newDay = position == 0 || !dateUtil.isSameDayGroup(workout.start, workouts[position - 1].start)
            holder.binding.date.visibility = newDay.toVisibility()
            holder.binding.date.text = if (newDay) dateUtil.dateStringRelative(workout.start, rh) else ""
            holder.binding.time.text = dateUtil.timeRangeString(workout.start, workout.end)
            holder.binding.time.setTextColor(
                if (running) rh.gac(context, app.aaps.core.ui.R.attr.activeColor) else holder.binding.duration.currentTextColor
            )
            holder.binding.duration.text = rh.gs(app.aaps.core.ui.R.string.format_mins, WorkoutDialog.minutes(workout).toInt())
            holder.binding.intensity.text = rh.gs(R.string.workouts_item_intensity, DecimalFormat("0.0").format(workout.intensity))
            holder.binding.running.visibility = running.toVisibility()
            holder.binding.root.setOnClickListener {
                WorkoutDialog.newInstance(workout).show(childFragmentManager, "WorkoutDialog")
            }
        }

        override fun getItemCount() = workouts.size

        inner class WorkoutViewHolder(view: View) : RecyclerView.ViewHolder(view) {

            val binding = TreatmentsWorkoutItemBinding.bind(view)
        }
    }
}
