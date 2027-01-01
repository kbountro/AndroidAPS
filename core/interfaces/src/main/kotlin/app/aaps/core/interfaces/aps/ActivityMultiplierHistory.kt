package app.aaps.core.interfaces.aps

/**
 * The multiplier AutoISF's activity monitor puts on the profile basal rate, over time. While it detects activity
 * (below 1) or inactivity (above 1), the loop's profile basal is the profile rate times it. Each loop run records the
 * multiplier it applied, and the insulin engine keeps using it afterwards for those minutes' profile baseline, the
 * profile basal times the multiplier: the basal the loop delivered is counted against it, whatever the loop chose to
 * deliver. When a weight of the activity curve or its floor changes, the record is worked out again with the new values
 * ([replace]).
 */
interface ActivityMultiplierHistory {

    /**
     * Records the loop run at [time]: [multiplier] is what the activity monitor had it apply to the profile basal rate,
     * 1 when it applied none.
     */
    fun record(time: Long, multiplier: Double)

    /** The multiplier the activity monitor had the loop apply to the profile basal rate at [time], 1.0 if none. */
    fun multiplierAt(time: Long): Double

    /**
     * Replaces what is recorded from the first of [runs] on with [runs]: loop runs, oldest first, as (time, multiplier),
     * with the multiplier each would have applied, as when the activity curve's settings change. What is recorded
     * before then holds up to then.
     */
    fun replace(runs: List<Pair<Long, Double>>)

    /**
     * Adds [runs], oldest first, for the time before what is recorded: those from the first recorded run on are left out,
     * so that what the loop itself recorded always stays, and the last of them holds no further than that run. For the
     * two days of an install whose preferences hold no record of their own, worked out from the stored step counts, so
     * that the insulin engine counts the basal delivered then against the rate the loop knew rather than the profile's.
     */
    fun addEarlier(runs: List<Pair<Long, Double>>)
}
