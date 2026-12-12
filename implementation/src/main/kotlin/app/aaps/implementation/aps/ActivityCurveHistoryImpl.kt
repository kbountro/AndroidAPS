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
 * entry per 5 minutes, the ratio to 0.01, and a stretch of runs with the same ratio as its first and last entry. The
 * entries of the versions that kept the activity curve's two parts instead are dropped: the next record replaces them,
 * and the plugin works the two days out again from the stored step counts.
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

    override fun record(time: Long, isfRatio: Double) {
        if (!valid(isfRatio)) return
        val entry = Entry(time, rounded(isfRatio))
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
                if (!valid(e.isfRatio) || (earlier.isNotEmpty() && e.time <= earlier.last().time)) continue
                val entry = Entry(e.time, rounded(e.isfRatio))
                if (earlier.isNotEmpty() && e.time / SLOT_MS == earlier.last().time / SLOT_MS) earlier[earlier.size - 1] = entry
                else closeLocked(earlier, entry)
            }
            if (earlier.isEmpty()) return
            list.addAll(0, earlier)
            pruneLocked(list, pending?.time ?: list.last().time)
            persistLocked(list)
        }
    }

    override fun replace(entries: List<Entry>) {
        val from = entries.firstOrNull()?.time ?: return
        synchronized(lock) {
            val list = loadedLocked()
            pending?.let { closeLocked(list, it) }
            pending = null
            val cut = list.indexOfFirst { it.time >= from }
            if (cut >= 0) {
                val kept = list.getOrNull(cut - 1)
                val removed = list[cut]
                list.subList(cut, list.size).clear()
                // a stretch of one ratio across the first new entry holds up to it
                if (kept != null && sameValues(kept, removed) && kept.time < from - 1) list.add(Entry(from - 1, kept.isfRatio))
            }
            // the entries as the loop would have recorded them: the last of each 5 minutes, the latest one still open
            var last: Entry? = null
            for (e in entries) {
                if (!valid(e.isfRatio) || (last != null && e.time <= last.time)) continue
                if (last != null && e.time / SLOT_MS != last.time / SLOT_MS) closeLocked(list, last)
                last = Entry(e.time, rounded(e.isfRatio))
            }
            pending = last
            (last ?: list.lastOrNull())?.let { pruneLocked(list, it.time) }
            persistLocked(list)
        }
    }

    override fun entries(from: Long, to: Long): List<Entry> = synchronized(lock) {
        val all = loadedLocked() + listOfNotNull(pending)
        val first = all.indexOfLast { it.time < from }.coerceAtLeast(0)
        all.subList(first, all.size).filter { it.time <= to }
    }

    /** Adds the closed slot's [entry]: one with the same ratio as the two before it moves the end of their stretch. */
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
        preferences.put(StringNonKey.ActivityCurveHistory, (list + listOfNotNull(pending)).joinToString(";") { "${it.time},${it.isfRatio}" })

    private fun valid(ratio: Double) = ratio > 0.0 && !ratio.isInfinite()

    private fun sameValues(a: Entry, b: Entry) = a.isfRatio == b.isfRatio

    private fun rounded(value: Double) = (value * 100.0).roundToLong() / 100.0

    private fun loadedLocked(): MutableList<Entry> {
        done?.let { return it }
        val list = ArrayList<Entry>()
        for (item in preferences.get(StringNonKey.ActivityCurveHistory).split(';')) {
            // time,isfRatio; the earlier versions' time,effort,recovery and time,applied,fast,late are no ISF ratios
            val f = item.split(',')
            if (f.size != 2) continue
            val time = f[0].toLongOrNull() ?: continue
            val ratio = f[1].toDoubleOrNull() ?: continue
            if (!valid(ratio)) continue
            if (list.isNotEmpty() && time < list.last().time) continue // keep them in order
            list.add(Entry(time, ratio))
        }
        done = list
        return list
    }
}
