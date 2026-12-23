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

    /**
     * At [time]: [uptake], the uptake the loop counted, as the CGM shows it, and [inBlood], what the muscle was taking up
     * then, which runs a CGM lag ahead of it; both mg/dL per hour, 0 where the loop counted none. The Physical activity
     * graph draws the two, and the gap between them is the lag's own content.
     */
    data class Entry(val time: Long, val uptake: Double, val inBlood: Double = uptake)

    /**
     * The uptake the loop expects from [time] on if the activity carries on as the loop takes it to, mg/dL per hour, one
     * entry a minute from [time] (ActivityCurve.effortForecast), and [glucose], all of it added up: the glucose the muscle
     * is still to take, mg/dL, which the loop counts as insulin on board over its own ISF (EffortAccounting). The latest
     * loop run's, for the Physical activity graph to draw ahead of now and the home screen's effective insulin on board;
     * null where the loop counts none. Not stored: it is replaced on every run.
     */
    data class Forecast(val time: Long, val uptake: DoubleArray, val glucose: Double) {

        override fun equals(other: Any?) = this === other ||
            (other is Forecast && time == other.time && glucose == other.glucose && uptake.contentEquals(other.uptake))

        override fun hashCode() = 31 * (31 * time.hashCode() + uptake.contentHashCode()) + glucose.hashCode()
    }

    /** See [Forecast]: the latest loop run's, or null. */
    var forecast: Forecast?

    /** Records the loop run at [time], see [Entry]. One older than the last recorded is left out. */
    fun record(time: Long, uptake: Double, inBlood: Double)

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
     * 0 otherwise. This is what the loop counted, as the CGM shows it, which the deviations take off.
     */
    fun uptakeAt(time: Long): Double

    /** As [uptakeAt], for what the muscle was taking up then ([Entry.inBlood]). */
    fun inBloodAt(time: Long): Double
}
