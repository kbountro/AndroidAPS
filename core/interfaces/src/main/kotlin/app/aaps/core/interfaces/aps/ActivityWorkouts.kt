package app.aaps.core.interfaces.aps

import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences

/**
 * The workouts marked by hand for the AutoISF activity curve ([ActivityWorkout]), oldest first: those that ended within
 * the last two days, as long as the curve's histories keep theirs ([KEEP_MS]), and the one running. The automation
 * actions "Start workout" and "End workout" start and end them; afterwards one can be changed or removed, and one
 * forgotten at the time added (Treatments, Workouts), and the activity curve is then worked out again from where it
 * changed (EventActivityWorkoutsChanged). Workouts do not overlap: starting one ends the one running, and a change or
 * an addition that would make two overlap is refused.
 * Kept in the preferences ([StringNonKey.ActivityWorkout]) as [encode] writes it, and changed there through [update].
 * Before the list the preferences held the last workout alone, which [decode] reads as a list of one.
 */
data class ActivityWorkouts(val workouts: List<ActivityWorkout>) {

    /** Why a change ([refusal]) cannot be made. */
    enum class Refusal { NOT_FOUND, INVALID, IN_FUTURE, TOO_OLD, OVERLAPS }

    /** The workout running at [time], null if none. */
    fun runningAt(time: Long): ActivityWorkout? = workouts.lastOrNull { it.isRunning(time) }

    /** The workouts that ended no more than [KEEP_MS] before [now], newest first: those that can still be changed. */
    fun recent(now: Long): List<ActivityWorkout> = workouts.filter { it.end >= now - KEEP_MS }.sortedByDescending { it.start }

    /**
     * A workout at [intensity] from [now] until [end]: one running is ended now, so that the curve keeps what it counted
     * of it and counts the new one from now on, and those that ended more than [KEEP_MS] before are dropped.
     */
    fun started(now: Long, end: Long, intensity: Double): ActivityWorkouts =
        ActivityWorkouts(endedAt(now) + ActivityWorkout(now, end, intensity))

    /** The workout running at [now] ended now, and those that ended more than [KEEP_MS] before dropped; null if none runs. */
    fun ended(now: Long): ActivityWorkouts? = if (runningAt(now) == null) null else ActivityWorkouts(endedAt(now))

    /**
     * Why [old] cannot be changed to [new] at [now], or [new] added when [old] is null; null if it can be: [new] must be a
     * workout ([ActivityWorkout.valid]), start no later than [now], and overlap no other workout. Nor may it start more
     * than [KEEP_MS] before [now], where the curve keeps nothing to work out again from, unless it starts where [old] did
     * or later: a workout listed ([recent]) that started before then can still be changed, but not moved further back.
     * Its end may lie ahead, as for one still running, or one ended too soon or added late that is still going on.
     */
    fun refusal(old: ActivityWorkout?, new: ActivityWorkout, now: Long): Refusal? = when {
        old != null && old !in workouts                                  -> Refusal.NOT_FOUND
        !new.valid()                                                     -> Refusal.INVALID
        new.start > now                                                  -> Refusal.IN_FUTURE
        new.start < now - KEEP_MS && (old == null || new.start < old.start) -> Refusal.TOO_OLD
        workouts.any { it != old && it.start < new.end && new.start < it.end } -> Refusal.OVERLAPS
        else                                                             -> null
    }

    /** [old] changed to [new] ([refusal]), the list kept in order; null if it cannot be. */
    fun changed(old: ActivityWorkout, new: ActivityWorkout, now: Long): ActivityWorkouts? =
        if (refusal(old, new, now) != null) null
        else ActivityWorkouts(workouts.map { if (it == old) new else it }.sortedBy { it.start })

    /** [new] added, a workout forgotten at the time ([refusal]), the list kept in order; null if it cannot be. */
    fun added(new: ActivityWorkout, now: Long): ActivityWorkouts? =
        if (refusal(null, new, now) != null) null else ActivityWorkouts((workouts + new).sortedBy { it.start })

    /** [old] removed; null if it is not in the list. */
    fun removed(old: ActivityWorkout): ActivityWorkouts? = if (old !in workouts) null else ActivityWorkouts(workouts - old)

    private fun endedAt(now: Long): List<ActivityWorkout> =
        workouts.filter { it.end >= now - KEEP_MS }.map { if (it.isRunning(now)) it.copy(end = now) else it }.filter { it.end > it.start }

    fun encode(): String = workouts.joinToString(";") { it.encode() }

    companion object {

        /** Two days, as long as the activity curve's histories keep theirs. */
        const val KEEP_MS = ActivityCurveHistory.KEEP_MS

        /** Held while the stored list is read, changed and written back ([update]). */
        private val storeLock = Any()

        /**
         * The stored list read, changed by [change] and written back, under one lock, so that changes made at the same
         * time (an automation action and the Workouts tab) cannot write over each other. Returns the list stored, or null
         * if [change] gave none, and then nothing is written.
         */
        fun update(preferences: Preferences, change: (ActivityWorkouts) -> ActivityWorkouts?): ActivityWorkouts? =
            synchronized(storeLock) {
                change(decode(preferences.get(StringNonKey.ActivityWorkout)))?.also { preferences.put(StringNonKey.ActivityWorkout, it.encode()) }
            }

        /**
         * [encode]'s string back, oldest first, leaving out what is malformed. The single workout the preferences held
         * before the list reads as a list of one.
         */
        fun decode(stored: String): ActivityWorkouts =
            ActivityWorkouts(stored.split(';').mapNotNull { ActivityWorkout.decode(it) }.sortedBy { it.start })
    }
}
