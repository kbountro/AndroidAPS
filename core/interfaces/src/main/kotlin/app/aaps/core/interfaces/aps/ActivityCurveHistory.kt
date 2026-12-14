package app.aaps.core.interfaces.aps

/**
 * The ratio AutoISF's activity monitor had the loop apply to the ISF (and iobTH) over the last two days, for the
 * overview's Physical activity graph: as each loop run applied it, and before the first such run as worked out from the
 * stored step counts. The ratio it had the loop apply to the basal rate is in [ActivityMultiplierHistory].
 */
interface ActivityCurveHistory {

    companion object {

        /** Two days, as long as [ActivityMultiplierHistory] keeps the basal ratio. */
        const val KEEP_MS = 48 * 60 * 60 * 1000L
    }

    /** At [time]: [isfRatio] is the ratio the activity monitor had the loop apply to the ISF and iobTH, 1 when it applied none. */
    data class Entry(val time: Long, val isfRatio: Double)

    /** Records the loop run at [time], see [Entry]. */
    fun record(time: Long, isfRatio: Double)

    /**
     * Adds [entries], oldest first, for the time before the first entry recorded: those from then on are left out, so
     * what the loop recorded always stays.
     */
    fun addEarlier(entries: List<Entry>)

    /** The entries from [from] to [to], oldest first, with the last one before [from] so that the line reaches it. */
    fun entries(from: Long, to: Long): List<Entry>

    /**
     * Replaces the entries from the first of [entries] on with [entries], oldest first, worked out again, as when the
     * activity curve's settings change. What is recorded before then stays.
     */
    fun replace(entries: List<Entry>)
}
