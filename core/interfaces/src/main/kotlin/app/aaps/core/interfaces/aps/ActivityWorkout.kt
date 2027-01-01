package app.aaps.core.interfaces.aps

/**
 * A workout marked by hand with the automation actions "Start workout" and "End workout", for the AutoISF activity
 * curve: from [start] until [end] the curve counts every minute at [intensity] at least, whatever the steps say, so that
 * a workout the step counter cannot see (gym, cycling, swimming) moves it as steps at that pace would. The longer the
 * workout runs, the more the curve's pools fill. Above intensity 1.2 the curve also counts the adrenaline of a hard
 * workout, which has the liver make up for the muscle's uptake (all of it from 1.6 on): the uptake then cuts the basal
 * rate after the workout rather than during it. Kept with the others in [ActivityWorkouts].
 */
data class ActivityWorkout(val start: Long, val end: Long, val intensity: Double) {

    /** Whether the workout is running at [now]. */
    fun isRunning(now: Long): Boolean = now in start until end

    /** Whether it is a workout the curve can count: it ends after it starts, at an intensity above 0 and up to [MAX_INTENSITY]. */
    fun valid(): Boolean = end > start && intensity > 0.0 && intensity <= MAX_INTENSITY

    fun encode(): String = "$start,$end,$intensity"

    companion object {

        /** The intensity of a workout unless set otherwise: the curve's vigorous level, about 6 METs (ActivityCurve). */
        const val DEFAULT_INTENSITY = 1.0

        /** How long a workout runs unless set otherwise or ended sooner, minutes. */
        const val DEFAULT_MINUTES = 90

        /** The highest intensity the activity curve counts. */
        const val MAX_INTENSITY = 2.0

        /** [encode]'s string back, or null if it is empty, malformed or holds no time. */
        fun decode(stored: String): ActivityWorkout? {
            val f = stored.split(',')
            if (f.size != 3) return null
            val start = f[0].toLongOrNull() ?: return null
            val end = f[1].toLongOrNull() ?: return null
            val intensity = f[2].toDoubleOrNull() ?: return null
            if (end <= start || !(intensity > 0.0) || intensity.isInfinite()) return null
            return ActivityWorkout(start, end, intensity)
        }
    }
}
