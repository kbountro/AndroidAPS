package app.aaps.core.interfaces.aps

/**
 * The AutoISF activity curve's two parts over the last day, for the overview's graph, as each loop run computed them. The
 * ratio the loop applied is in [ActivityMultiplierHistory].
 */
interface ActivityCurveHistory {

    /** A loop run at [time]: [fast] and [late] are the activity curve's fast and late parts, before the floor. */
    data class Entry(val time: Long, val fast: Double, val late: Double)

    /** Records the loop run at [time], see [Entry]. */
    fun record(time: Long, fast: Double, late: Double)

    /** The entries from [from] to [to], oldest first, with the last one before [from] so that the lines reach it. */
    fun entries(from: Long, to: Long): List<Entry>
}
