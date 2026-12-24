package app.aaps.core.interfaces.rx.events

/**
 * The workouts marked by hand for the AutoISF activity curve (ActivityWorkouts) were changed, from [from] on: the curve,
 * the histories worked out from it and the insulin on board are worked out again from there.
 */
class EventActivityWorkoutsChanged(val from: Long) : Event()
