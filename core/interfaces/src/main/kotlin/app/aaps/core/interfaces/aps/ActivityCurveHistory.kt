package app.aaps.core.interfaces.aps

/**
 * The AutoISF activity curve's two parts over the last two days, for the overview's Physical activity graph: as each loop
 * run computed them, and before the first such run as worked out from the stored step counts. The ratio the loop applied
 * is in [ActivityMultiplierHistory].
 */
interface ActivityCurveHistory {

    companion object {

        /** Two days, as long as [ActivityMultiplierHistory] keeps the ratio applied. */
        const val KEEP_MS = 48 * 60 * 60 * 1000L
    }

    /** At [time]: [effort] and [recovery] are the activity curve's two parts, before the floor. */
    data class Entry(val time: Long, val effort: Double, val recovery: Double)

    /** Records the loop run at [time], see [Entry]. */
    fun record(time: Long, effort: Double, recovery: Double)

    /**
     * Adds [entries], oldest first, for the time before the first entry recorded: those from then on are left out, so
     * what the loop recorded always stays.
     */
    fun addEarlier(entries: List<Entry>)

    /** The entries from [from] to [to], oldest first, with the last one before [from] so that the lines reach it. */
    fun entries(from: Long, to: Long): List<Entry>
}
