package app.aaps.core.interfaces.aps

/**
 * Sick days: a percentage on the insulin need, switched on and off by hand with the switch on the profile page, on top
 * of whatever profile switch is in force. While a sick day runs, AutoISF takes the basal rate times its factor and the
 * ISF and the carb ratio divided by it, as a profile switch percentage would, without being one: a temporary profile
 * switch can go on top, its percentage multiplying the sick day's, and when it ends the sick day still runs. A sick day
 * runs until switched off ([OPEN_END]). Kept in the preferences (StringNonKey.SickDays) as [encode] writes it: the sick
 * days of the last two days and the one running, oldest first.
 *
 * The insulin engine counts the factor in force in the profile baseline over the whole sick period, the sick days that
 * follow each other with no time between ([periodStartAt]), so that changing the percentage of a running sick day, which
 * starts one at the new percentage that follows it, does not turn the insulin given for the one before into insulin on
 * board. A running sick period can be moved to have started earlier, as when the sickness began before the switch was
 * switched on ([withPeriodStart]): the insulin on board and what is worked out from it then count it from then on.
 */
data class SickDays(val days: List<SickDay>) {

    /** From [start] until [end] ([OPEN_END] while it runs until switched off), [percentage] of the insulin need. */
    data class SickDay(val start: Long, val end: Long, val percentage: Int) {

        /** The factor on the insulin need: the basal rate's, and the ISF's and carb ratio's divisor. */
        val factor: Double get() = percentage / 100.0

        fun isRunning(time: Long): Boolean = time in start until end
    }

    /** The sick day running at [time], null if none. */
    fun runningAt(time: Long): SickDay? = days.lastOrNull { it.isRunning(time) }

    /** The factor on the insulin need at [time]: the running sick day's, 1 if none runs. */
    fun factorAt(time: Long): Double = runningAt(time)?.factor ?: 1.0

    /**
     * Where the sick period running at [time] started: the start of the first of the sick days that follow each other
     * with no time between them, up to the one running then. Null if none runs then.
     */
    fun periodStartAt(time: Long): Long? {
        var start = runningAt(time)?.start ?: return null
        while (true) start = days.lastOrNull { it.end == start && it.start < start }?.start ?: return start
    }

    /**
     * A sick day of [percentage] from [now] until switched off: one running is ended now, so that the two follow each
     * other, and those that ended more than two days before are dropped.
     */
    fun started(now: Long, percentage: Int): SickDays = SickDays(endedAt(now) + SickDay(now, OPEN_END, percentage))

    /**
     * The earliest the sick period running at [now] can be moved to start ([withPeriodStart]): [MAX_SINCE_MS] before
     * [now], and not before the sick day before it ended, which it then follows. Null if none runs.
     */
    fun earliestPeriodStart(now: Long): Long? {
        val start = periodStartAt(now) ?: return null
        val endBefore = days.filter { it.end <= start }.maxOfOrNull { it.end } ?: Long.MIN_VALUE
        return maxOf(now - MAX_SINCE_MS, endBefore)
    }

    /**
     * The sick period running at [now] moved to start at [since]: the first of its sick days starts then instead, held
     * from [earliestPeriodStart] to [now] and before that sick day's end. Null if none runs, or if it cannot be moved
     * (its first sick day ended before [earliestPeriodStart]).
     */
    fun withPeriodStart(now: Long, since: Long): SickDays? {
        val start = periodStartAt(now) ?: return null
        val earliest = earliestPeriodStart(now) ?: return null
        val first = days.last { it.start == start }
        val latest = minOf(now, first.end - 1)
        if (latest < earliest) return null
        val moved = first.copy(start = since.coerceIn(earliest, latest))
        return SickDays(days.map { if (it === first) moved else it })
    }

    /** The sick day running at [now] ended now, and those that ended more than two days before dropped; null if none runs. */
    fun ended(now: Long): SickDays? = if (runningAt(now) == null) null else SickDays(endedAt(now))

    private fun endedAt(now: Long): List<SickDay> =
        days.filter { it.end >= now - KEEP_MS }.map { if (it.isRunning(now)) it.copy(end = now) else it }.filter { it.end > it.start }

    fun encode(): String = days.joinToString(";") { "${it.start},${it.end},${it.percentage}" }

    companion object {

        /** The percentage of a sick day unless set otherwise. */
        const val DEFAULT_PERCENTAGE = 120

        /** The lowest and the highest percentage of a sick day, as for a profile switch percentage. */
        const val MIN_PERCENTAGE = 50
        const val MAX_PERCENTAGE = 250

        /** The end of a sick day that runs until switched off. */
        const val OPEN_END = Long.MAX_VALUE

        /** How far back a running sick period can be moved to have started ([withPeriodStart]): a day. */
        const val MAX_SINCE_MS = 24 * 60 * 60 * 1000L

        /** Sick days that ended longer ago are dropped: the insulin engine reads no further back. */
        const val KEEP_MS = 48 * 60 * 60 * 1000L

        val NONE = SickDays(emptyList())

        /** [encode]'s string back: the well-formed sick days in it, in order; none for an empty or missing string. */
        fun decode(stored: String?): SickDays {
            if (stored.isNullOrEmpty()) return NONE
            val days = ArrayList<SickDay>()
            for (item in stored.split(';')) {
                val f = item.split(',')
                if (f.size != 3) continue
                val start = f[0].toLongOrNull() ?: continue
                val end = f[1].toLongOrNull() ?: continue
                val percentage = f[2].toIntOrNull() ?: continue
                if (end <= start || percentage !in 1..1000) continue
                if (days.isNotEmpty() && start < days.last().start) continue // keep them in order
                days.add(SickDay(start, end, percentage))
            }
            return SickDays(days)
        }
    }
}
