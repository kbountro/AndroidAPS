package app.aaps.implementation.aps

import app.aaps.core.interfaces.aps.ActivityCurveHistory
import app.aaps.core.interfaces.aps.ActivityCurveHistory.Companion.KEEP_MS
import app.aaps.core.interfaces.aps.ActivityCurveHistory.Entry
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * [ActivityCurveHistory] kept in the preferences, so that it survives a restart without a database change: at most one
 * entry per 5 minutes, the values to 0.01, and a stretch of runs with the same values as its first and last entry.
 */
@Singleton
class ActivityCurveHistoryImpl @Inject constructor(
    private val preferences: Preferences
) : ActivityCurveHistory {

    companion object {

        /** At most one entry per 5 minutes: a later run in the same 5 minutes takes the place of the earlier one. */
        const val SLOT_MS = 5 * 60 * 1000L
    }

    private val lock = Any()

    /** The entries of the 5-minute slots before [pending]'s, oldest first. */
    private var done: MutableList<Entry>? = null

    /** The latest run, in the slot still open. */
    private var pending: Entry? = null

    override fun record(time: Long, effort: Double, recovery: Double) {
        if (!valid(effort, recovery)) return
        val entry = Entry(time, rounded(effort), rounded(recovery))
        synchronized(lock) {
            val list = loadedLocked()
            val latest = pending ?: list.lastOrNull()
            if (latest != null && time < latest.time) return // older than what is recorded
            val open = pending
            if (open == null || time / SLOT_MS != open.time / SLOT_MS) {
                open?.let { closeLocked(list, it) }
                pruneLocked(list, time)
            }
            pending = entry
            persistLocked(list)
        }
    }

    override fun addEarlier(entries: List<Entry>) {
        synchronized(lock) {
            val list = loadedLocked()
            val first = list.firstOrNull()?.time ?: pending?.time ?: Long.MAX_VALUE
            val earlier = ArrayList<Entry>()
            for (e in entries) {
                if (e.time >= first) break
                if (!valid(e.effort, e.recovery) || (earlier.isNotEmpty() && e.time <= earlier.last().time)) continue
                val entry = Entry(e.time, rounded(e.effort), rounded(e.recovery))
                if (earlier.isNotEmpty() && e.time / SLOT_MS == earlier.last().time / SLOT_MS) earlier[earlier.size - 1] = entry
                else closeLocked(earlier, entry)
            }
            if (earlier.isEmpty()) return
            list.addAll(0, earlier)
            pruneLocked(list, pending?.time ?: list.last().time)
            persistLocked(list)
        }
    }

    override fun entries(from: Long, to: Long): List<Entry> = synchronized(lock) {
        val all = loadedLocked() + listOfNotNull(pending)
        val first = all.indexOfLast { it.time < from }.coerceAtLeast(0)
        all.subList(first, all.size).filter { it.time <= to }
    }

    /** Adds the closed slot's [entry]: one with the same values as the two before it moves the end of their stretch. */
    private fun closeLocked(list: MutableList<Entry>, entry: Entry) {
        val n = list.size
        if (n >= 2 && sameValues(list[n - 1], entry) && sameValues(list[n - 2], entry)) list[n - 1] = entry
        else list.add(entry)
    }

    /** Drops what is older than [KEEP_MS] before [time], keeping the last entry before it, where the lines start. */
    private fun pruneLocked(list: MutableList<Entry>, time: Long) {
        val cut = list.indexOfLast { it.time < time - KEEP_MS }
        if (cut > 0) list.subList(0, cut).clear()
    }

    private fun persistLocked(list: List<Entry>) =
        preferences.put(StringNonKey.ActivityCurveHistory, (list + listOfNotNull(pending)).joinToString(";") { "${it.time},${it.effort},${it.recovery}" })

    private fun valid(vararg values: Double) = values.all { it >= 0.0 && !it.isInfinite() }

    private fun sameValues(a: Entry, b: Entry) = a.effort == b.effort && a.recovery == b.recovery

    private fun rounded(value: Double) = (value * 100.0).roundToLong() / 100.0

    private fun loadedLocked(): MutableList<Entry> {
        done?.let { return it }
        val list = ArrayList<Entry>()
        for (item in preferences.get(StringNonKey.ActivityCurveHistory).split(';')) {
            // time,effort,recovery; the first version also kept the ratio applied before the two parts, which is skipped
            val f = item.split(',')
            if (f.size != 3 && f.size != 4) continue
            val time = f[0].toLongOrNull() ?: continue
            val values = f.takeLast(2).map { it.toDoubleOrNull() }
            if (values.any { it == null || !(it >= 0.0) || it.isInfinite() }) continue
            if (list.isNotEmpty() && time < list.last().time) continue // keep them in order
            list.add(Entry(time, values[0]!!, values[1]!!))
        }
        done = list
        return list
    }
}
