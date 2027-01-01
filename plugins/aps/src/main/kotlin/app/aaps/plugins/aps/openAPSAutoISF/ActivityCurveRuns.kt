package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.ActivityCurveHistory
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * What the activity curve gave the loop runs of the last two days, so that their ratios and the uptake the loop counted
 * can be worked out again with other settings ([ActivityCurve.applied], [ActivityCurve.appliedEffort]). The pools do not
 * depend on the weights or the floor, which only turn them into ratios and an uptake: when one of these changes, the
 * basal ratios the insulin engine counts the delivered basal against (ActivityMultiplierHistory), the ISF ratios of the
 * Physical activity graph (ActivityCurveHistory) and the uptake the past deviations take off (ActivityEffortHistory) are
 * worked out again from these runs. When a workout marked by hand is changed afterwards, the pools themselves are
 * worked out again, from the run before the change on ([replace]): each run keeps the minute its pools were brought up
 * to, so that the curve can be taken up again from there. At most one run per 5 minutes, the last, for two days and the
 * run before them, as long as the histories keep theirs; kept in the preferences, so that they survive a restart.
 */
internal class ActivityCurveRuns(private val preferences: Preferences) {

    /**
     * A loop run at [time]: the curve's [pools], and [otherwise], the ratio the activity monitor set then where the curve
     * gave none (inactivity's, or 1), null if it set none at all (switched off, or a temp target set the ratio instead),
     * and then counted no uptake either. The pools were brought up to the end of [minute] (ActivityCurve.advance): the
     * minute before the run's own, or earlier while the loop waited for the watch's steps. A run worked out from the step
     * counts in the database, and one recorded before the minute was kept, is taken to be at the minute [time] falls in.
     */
    data class Run(val time: Long, val pools: ActivityCurve.State, val otherwise: Double?, val minute: Long = time / 60_000L)

    companion object {

        /** At most one run per 5 minutes: a later run in the same 5 minutes takes the place of the earlier one. */
        const val SLOT_MS = 5 * 60 * 1000L

        /** Two days, as long as the ratio histories keep theirs. */
        const val KEEP_MS = ActivityCurveHistory.KEEP_MS

        /** The most the CGM stage can hold: the fast and carry-over pools both full ([ActivityCurve.MAX_INTENSITY] each). */
        const val SEEN_MAX = 2.0 * ActivityCurve.MAX_INTENSITY
    }

    private val lock = Any()
    private var loaded: MutableList<Run>? = null

    /** Records [run], the latest loop run. One older than the last recorded is left out. */
    fun record(run: Run) {
        if (!valid(run)) return
        synchronized(lock) {
            val list = loadedLocked()
            val last = list.lastOrNull()
            if (last != null && run.time < last.time) return
            if (last != null && run.time / SLOT_MS == last.time / SLOT_MS) list[list.size - 1] = run else list.add(run)
            pruneLocked(list, run.time)
            persistLocked(list)
        }
    }

    /**
     * Adds [runs], oldest first, worked out for the time before the first run recorded: those from then on are left out,
     * so that what the loop recorded always stays.
     */
    fun addEarlier(runs: List<Run>) {
        synchronized(lock) {
            val list = loadedLocked()
            val first = list.firstOrNull()?.time ?: Long.MAX_VALUE
            val earlier = ArrayList<Run>()
            for (run in runs) {
                if (run.time >= first) break
                if (!valid(run) || (earlier.isNotEmpty() && run.time <= earlier.last().time)) continue
                if (earlier.isNotEmpty() && run.time / SLOT_MS == earlier.last().time / SLOT_MS) earlier[earlier.size - 1] = run
                else earlier.add(run)
            }
            if (earlier.isEmpty()) return
            list.addAll(0, earlier)
            pruneLocked(list, list.last().time)
            persistLocked(list)
        }
    }

    /**
     * Replaces the runs from the first of [runs] on with [runs], oldest first, worked out again, as when a workout marked
     * by hand is changed. What is recorded before then stays.
     */
    fun replace(runs: List<Run>) {
        val from = runs.firstOrNull()?.time ?: return
        synchronized(lock) {
            val list = loadedLocked()
            list.removeAll { it.time >= from }
            for (run in runs) {
                if (!valid(run) || (list.isNotEmpty() && run.time <= list.last().time)) continue
                if (list.isNotEmpty() && run.time / SLOT_MS == list.last().time / SLOT_MS) list[list.size - 1] = run else list.add(run)
            }
            list.lastOrNull()?.let { pruneLocked(list, it.time) }
            persistLocked(list)
        }
    }

    /** The runs, oldest first. */
    fun runs(): List<Run> = synchronized(lock) { ArrayList(loadedLocked()) }

    /** The time of the first run, null if there is none. */
    fun firstTime(): Long? = synchronized(lock) { loadedLocked().firstOrNull()?.time }

    private fun valid(run: Run): Boolean {
        val p = run.pools
        return listOf(p.fast, p.carry, p.late, p.adrenaline, p.seen).all { it >= 0.0 && !it.isInfinite() } &&
            p.adrenaline <= 1.0 && p.seen <= SEEN_MAX && (run.otherwise == null || (run.otherwise > 0.0 && !run.otherwise.isInfinite()))
    }

    /** Drops what is older than [KEEP_MS] before [time], keeping the last run before it, where the histories start. */
    private fun pruneLocked(list: MutableList<Run>, time: Long) {
        val cut = list.indexOfLast { it.time < time - KEEP_MS }
        if (cut > 0) list.subList(0, cut).clear()
    }

    private fun persistLocked(list: List<Run>) =
        preferences.put(StringNonKey.ActivityCurveRuns, list.joinToString(";") { encode(it) })

    /** time,fast,carry,late,adrenaline,seen,otherwise,minute: the pools to a millionth, otherwise empty when null. */
    private fun encode(run: Run): String = with(run) {
        "$time,${plain(pools.fast, 6)},${plain(pools.carry, 6)},${plain(pools.late, 6)},${plain(pools.adrenaline, 6)}," +
            "${plain(pools.seen, 6)},${otherwise?.let { plain(it, 4) } ?: ""},$minute"
    }

    private fun plain(value: Double, decimals: Int): String =
        BigDecimal(value).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private fun loadedLocked(): MutableList<Run> {
        loaded?.let { return it }
        val list = ArrayList<Run>()
        for (item in preferences.get(StringNonKey.ActivityCurveRuns).split(';')) {
            // time,fast,carry,late,adrenaline,seen,otherwise,minute. A row from before the minute was kept has seven
            // fields, and is taken to be at the minute its time falls in. A row from before the CGM stage has six fields
            // and no seen, which reads as a sensor that has caught up with the uptake the pools hold. The version before
            // that kept what the basal rate cleared (mg/dL per hour) where seen now stands: such a row is read as this one
            // and then thrown out by [valid], since the glucose a basal rate clears is far above anything a pool can hold.
            val raw = item.split(',')
            val f = if (raw.size == 6) raw.subList(0, 5) + "" + raw[5] else raw
            if (f.size != 7 && f.size != 8) continue
            val time = f[0].toLongOrNull() ?: continue
            val values = f.subList(1, 5).map { it.toDoubleOrNull() }
            if (values.any { it == null }) continue
            val pools = ActivityCurve.State(values[0]!!, values[1]!!, values[2]!!, values[3]!!)
            val seen = if (f[5].isEmpty()) (pools.fast + pools.carry) * (1.0 - pools.adrenaline)
            else f[5].toDoubleOrNull() ?: continue
            val otherwise = if (f[6].isEmpty()) null else f[6].toDoubleOrNull() ?: continue
            val minute = if (f.size == 8) f[7].toLongOrNull() ?: continue else time / 60_000L
            val run = Run(time, pools.copy(seen = seen), otherwise, minute)
            if (!valid(run) || (list.isNotEmpty() && time <= list.last().time)) continue // keep them in order
            list.add(run)
        }
        loaded = list
        return list
    }
}
