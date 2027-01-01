package app.aaps.implementation.aps

import app.aaps.core.interfaces.aps.ActivityEffortHistory
import app.aaps.core.interfaces.aps.ActivityEffortHistory.Companion.HOLD_MS
import app.aaps.core.interfaces.aps.ActivityEffortHistory.Companion.KEEP_MS
import app.aaps.core.interfaces.aps.ActivityEffortHistory.Entry
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * [ActivityEffortHistory] kept in the preferences, so that it survives a restart without a database change: at most one
 * entry per 5 minutes, the last, each uptake to 0.01 mg/dL per hour, and a stretch of runs that counted none as its first
 * entry alone, which then holds until the next one. A row stored before the uptake in blood was kept beside the counted
 * one has two fields and reads as the same for both.
 */
@Singleton
class ActivityEffortHistoryImpl @Inject constructor(
    private val preferences: Preferences
) : ActivityEffortHistory {

    companion object {

        /** At most one entry per 5 minutes: a later run in the same 5 minutes takes the place of the earlier one. */
        const val SLOT_MS = 5 * 60 * 1000L
    }

    private val lock = Any()
    private var loaded: MutableList<Entry>? = null

    /** What [uptakeAt] and [inBloodAt] read without locking: the entries' times and uptakes, oldest first. */
    @Volatile private var times = LongArray(0)
    @Volatile private var uptakes = DoubleArray(0)
    @Volatile private var inBloods = DoubleArray(0)

    @Volatile override var forecast: ActivityEffortHistory.Forecast? = null

    override fun record(time: Long, uptake: Double, inBlood: Double) {
        if (!valid(uptake) || !valid(inBlood)) return
        synchronized(lock) {
            val list = loadedLocked()
            val last = list.lastOrNull()
            if (last != null && time < last.time) return
            addLocked(list, Entry(time, rounded(uptake), rounded(inBlood)))
            pruneLocked(list, time)
            saveLocked(list)
        }
    }

    override fun addEarlier(entries: List<Entry>) {
        synchronized(lock) {
            val list = loadedLocked()
            val first = list.firstOrNull()?.time ?: Long.MAX_VALUE
            val earlier = ArrayList<Entry>()
            for (e in entries) {
                if (e.time >= first) break
                if (!valid(e.uptake) || !valid(e.inBlood) || (earlier.isNotEmpty() && e.time <= earlier.last().time)) continue
                addLocked(earlier, Entry(e.time, rounded(e.uptake), rounded(e.inBlood)))
            }
            if (earlier.isEmpty()) return
            // a stretch of none at the end of the earlier entries holds on up to the first recorded one
            list.addAll(0, earlier)
            pruneLocked(list, list.last().time)
            saveLocked(list)
        }
    }

    override fun replace(entries: List<Entry>) {
        val from = entries.firstOrNull()?.time ?: return
        synchronized(lock) {
            val list = loadedLocked()
            list.removeAll { it.time >= from }
            for (e in entries) {
                if (!valid(e.uptake) || !valid(e.inBlood) || (list.isNotEmpty() && e.time < list.last().time)) continue
                addLocked(list, Entry(e.time, rounded(e.uptake), rounded(e.inBlood)))
            }
            list.lastOrNull()?.let { pruneLocked(list, it.time) }
            saveLocked(list)
        }
    }

    override fun firstTime(): Long? = synchronized(lock) { loadedLocked().firstOrNull()?.time }

    override fun uptakeAt(time: Long): Double = at(time) { uptakes }

    override fun inBloodAt(time: Long): Double = at(time) { inBloods }

    /** The value [which] holds in the entry in force at [time], 0 where none is. */
    private inline fun at(time: Long, which: () -> DoubleArray): Double {
        val t: LongArray
        val v: DoubleArray
        synchronized(lock) {
            loadedLocked()
            t = times
            v = which()
        }
        // the last entry at or before time
        var lo = 0
        var hi = t.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (t[mid] <= time) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        if (found < 0 || time - t[found] > HOLD_MS) return 0.0
        return v[found]
    }

    /**
     * Adds [entry], the latest, to [list]: in the same 5 minutes as the last one, in its place; none after none is left out,
     * since the first of a stretch of none holds until the next entry.
     */
    private fun addLocked(list: MutableList<Entry>, entry: Entry) {
        val last = list.lastOrNull()
        when {
            last != null && entry.time / SLOT_MS == last.time / SLOT_MS -> {
                list[list.size - 1] = entry
                // the slot's entry became none after none: the stretch of none starts at the one before
                val before = list.getOrNull(list.size - 2)
                if (none(entry) && before != null && none(before)) list.removeAt(list.size - 1)
            }

            last != null && none(entry) && none(last) -> Unit
            else -> list.add(entry)
        }
    }

    /** Drops what is older than [KEEP_MS] before [time], keeping the last entry before it, which holds from there. */
    private fun pruneLocked(list: MutableList<Entry>, time: Long) {
        val cut = list.indexOfLast { it.time < time - KEEP_MS }
        if (cut > 0) list.subList(0, cut).clear()
    }

    private fun saveLocked(list: List<Entry>) {
        publishLocked(list)
        preferences.put(StringNonKey.ActivityEffortHistory, list.joinToString(";") { "${it.time},${it.uptake},${it.inBlood}" })
    }

    private fun publishLocked(list: List<Entry>) {
        uptakes = DoubleArray(list.size) { list[it].uptake }
        inBloods = DoubleArray(list.size) { list[it].inBlood }
        times = LongArray(list.size) { list[it].time }
    }

    private fun valid(uptake: Double) = uptake >= 0.0 && !uptake.isInfinite()

    /** Whether [entry] counted no uptake at all, neither shown nor in blood. */
    private fun none(entry: Entry) = entry.uptake == 0.0 && entry.inBlood == 0.0

    private fun rounded(value: Double) = (value * 100.0).roundToLong() / 100.0

    private fun loadedLocked(): MutableList<Entry> {
        loaded?.let { return it }
        val list = ArrayList<Entry>()
        for (item in preferences.get(StringNonKey.ActivityEffortHistory).split(';')) {
            val f = item.split(',')
            if (f.size != 2 && f.size != 3) continue
            val time = f[0].toLongOrNull() ?: continue
            val uptake = f[1].toDoubleOrNull() ?: continue
            // a row from before the uptake in blood was kept: the same for both
            val inBlood = if (f.size == 3) f[2].toDoubleOrNull() ?: continue else uptake
            if (!valid(uptake) || !valid(inBlood) || (list.isNotEmpty() && time <= list.last().time)) continue // keep them in order
            list.add(Entry(time, uptake, inBlood))
        }
        loaded = list
        publishLocked(list)
        return list
    }
}
