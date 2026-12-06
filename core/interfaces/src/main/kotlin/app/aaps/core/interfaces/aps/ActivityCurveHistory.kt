package app.aaps.core.interfaces.aps

/**
 * The AutoISF activity curve over the last day, for the overview's graph: at each loop run, the ratio the activity monitor
 * had the loop put on the basal rate and the curve's two parts.
 */
interface ActivityCurveHistory {

    /**
     * A loop run at [time]: [applied] is the ratio the activity monitor had the loop put on the basal rate and iobTH, 1
     * when it applied none; [fast] and [late] are the activity curve's fast and late parts, before the floor.
     */
    data class Entry(val time: Long, val applied: Double, val fast: Double, val late: Double)

    /** Records the loop run at [time], see [Entry]. */
    fun record(time: Long, applied: Double, fast: Double, late: Double)

    /** The entries from [from] to [to], oldest first, with the last one before [from] so that the lines reach it. */
    fun entries(from: Long, to: Long): List<Entry>
}
