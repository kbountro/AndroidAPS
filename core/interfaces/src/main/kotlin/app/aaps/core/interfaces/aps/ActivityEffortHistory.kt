package app.aaps.core.interfaces.aps

/**
 * The working muscle's insulin-free glucose uptake that AutoISF's activity monitor had the loop count as insulin activity
 * (the activity curve's effort part), mg/dL per hour, over the last two days. Each loop run counts the uptake of its own
 * time in its BGI; the deviations of the past 5-minute steps (autosens, carbs on board, the graphs) take off the uptake
 * in force then ([uptakeAt]) too, so that the glucose the muscle took up is not read as a change in the sensitivity or in
 * the absorption of carbs. Versions before this record cut the basal rate for it instead (ActivityMultiplierHistory)
 * and recorded nothing here.
 */
interface ActivityEffortHistory {

    companion object {

        /** Two days, as long as the other activity histories keep theirs. */
        const val KEEP_MS = ActivityCurveHistory.KEEP_MS

        /** A loop run's uptake holds until the next run, at most this long: the loop runs every 5 minutes. */
        const val HOLD_MS = 10 * 60 * 1000L
    }

    /** At [time]: [uptake], mg/dL per hour, 0 where the loop counted none. */
    data class Entry(val time: Long, val uptake: Double)

    /** Records the loop run at [time], see [Entry]. One older than the last recorded is left out. */
    fun record(time: Long, uptake: Double)

    /**
     * Adds [entries], oldest first, for the time before the first entry recorded: those from then on are left out, so
     * that what the loop recorded always stays.
     */
    fun addEarlier(entries: List<Entry>)

    /**
     * Replaces the entries from the first of [entries] on with [entries], oldest first, worked out again, as when the
     * activity curve's settings change. What is recorded before then stays.
     */
    fun replace(entries: List<Entry>)

    /** The time of the first entry, null if there is none. */
    fun firstTime(): Long?

    /**
     * The uptake in force at [time], mg/dL per hour: the last entry at or before it, if it is at most [HOLD_MS] older;
     * 0 otherwise.
     */
    fun uptakeAt(time: Long): Double
}
