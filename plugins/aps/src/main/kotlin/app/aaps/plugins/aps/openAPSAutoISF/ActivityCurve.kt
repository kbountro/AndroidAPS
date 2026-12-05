package app.aaps.plugins.aps.openAPSAutoISF

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * The activity monitor's sensitivity ratio from the phone's step counts, built from exercise physiology. Steps arrive
 * per minute (StepService) and every minute moves three pools:
 *
 *  - [State.fast]: working muscle's own glucose uptake, which needs no insulin and follows the effort within minutes
 *    (Breton 2008's heart-rate term, with its 5-minute response);
 *  - [State.carry]: what of that uptake lingers once the effort stops. It fills while you move and empties over 40
 *    minutes, so it is all but gone 2 hours after (the insulin-independent phase after exercise), and what is left
 *    after a bout grows with its length;
 *  - [State.late]: the raised insulin sensitivity of the hours after, which builds with the work done, saturates as
 *    the muscle's glycogen to replace runs out, and fades over 10 hours (Breton 2008, Dalla Man 2009).
 *
 * A minute counts at its own pace, but only while it and the 4 minutes before it hold more than [GATE_STEPS] steps (40
 * a minute): a walk counts within a minute or two of starting, the fast minutes of stop-and-go walking count at their
 * pace, and moving around the house, which the profile already holds, does not count.
 *
 * Every session pours into the same pools, so any number of sessions add up, each on top of what the earlier ones left;
 * the late pool's saturation makes each further session add less.
 *
 * The ratio is Breton's glucose equation held flat: the fast uptake takes out part of the insulin need and the raised
 * sensitivity divides what is left,
 *
 *     ratio = max(floor, (1 - FAST_STRENGTH * fastWeight * (fast + carry)) / (1 + lateWeight * late)),
 *
 * rounded to 0.01, so that the last traces of the late pool count as no activity at all.
 */
internal object ActivityCurve {

    /** Below this many steps in a minute stepping is incidental or sporadic (Tudor-Locke's cadence bands): no intensity. */
    const val THRESHOLD_STEPS_PER_MINUTE = 40.0

    /** A minute counts only while it and the [GATE_MINUTES] - 1 before it hold more than this many steps. */
    const val GATE_STEPS = 200
    const val GATE_MINUTES = 5

    /** Time constant of the fast pool, minutes. */
    const val FAST_MINUTES = 5.0

    /** Time constant of the carry-over pool, minutes. */
    const val CARRY_MINUTES = 40.0

    /** At intensity 1 the late pool fills toward saturation with this time constant, minutes. */
    const val LATE_DOSE_MINUTES = 90.0

    /** Time constant the late pool fades with, minutes. */
    const val LATE_MINUTES = 600.0

    /** Share of the profile's insulin need that the fast and carry-over pools take out per unit, at fast weight 1. */
    const val FAST_STRENGTH = 2.5

    data class State(val fast: Double = 0.0, val carry: Double = 0.0, val late: Double = 0.0)

    /**
     * Intensity of a minute: metabolic rate above rest in units of the vigorous threshold, (METs - 1) / 5, from its
     * cadence (CADENCE-Adults: 100 steps/min is about 3 METs, 130 about 6). 0 up to [THRESHOLD_STEPS_PER_MINUTE], 0.4 at
     * 100, 1 at 130, then 0.02 more per step/min (running), at most 2.
     */
    fun intensity(stepsPerMinute: Double): Double = when {
        !(stepsPerMinute > THRESHOLD_STEPS_PER_MINUTE) -> 0.0
        stepsPerMinute <= 100.0                         -> 0.4 * (stepsPerMinute - THRESHOLD_STEPS_PER_MINUTE) / (100.0 - THRESHOLD_STEPS_PER_MINUTE)
        stepsPerMinute <= 130.0                         -> 0.4 + 0.6 * (stepsPerMinute - 100.0) / 30.0
        else                                            -> min(2.0, 1.0 + 0.02 * (stepsPerMinute - 130.0))
    }

    /** The pools after one minute at intensity [u], exact for an even effort over the minute. */
    fun step(state: State, u: Double): State {
        val fast = u + (state.fast - u) * exp(-1.0 / FAST_MINUTES)
        val carry = u + (state.carry - u) * exp(-1.0 / CARRY_MINUTES)
        // dLate/dt = u (1 - late) / LATE_DOSE_MINUTES - late / LATE_MINUTES
        val k = u / LATE_DOSE_MINUTES + 1.0 / LATE_MINUTES
        val lateTarget = u / LATE_DOSE_MINUTES / k
        val late = lateTarget + (state.late - lateTarget) * exp(-k)
        return State(fast, carry, late)
    }

    /** The pools after [minutes] minutes that count nothing. */
    fun rest(state: State, minutes: Long): State {
        if (minutes <= 0) return state
        val m = minutes.toDouble()
        return State(state.fast * exp(-m / FAST_MINUTES), state.carry * exp(-m / CARRY_MINUTES), state.late * exp(-m / LATE_MINUTES))
    }

    /**
     * Brings [state], last updated through minute [lastMinute], up to the minute before [currentMinute] (the last
     * complete one) from [minutes]: the completed minutes that have steps, as (minute, steps), oldest first, from the
     * [GATE_MINUTES] - 1 minutes before [lastMinute] + 1 on, for the gate. Minutes that are missing (no steps, or from
     * before the app was running) count as no steps. Returns the new last minute and pools.
     */
    fun advance(lastMinute: Long, state: State, currentMinute: Long, minutes: List<Pair<Long, Int>>): Pair<Long, State> {
        val target = currentMinute - 1
        if (target <= lastMinute) return lastMinute to state
        val steps = minutes.toMap()
        var at = lastMinute
        var pools = state
        for ((minute, n) in minutes) {
            if (minute <= lastMinute || minute > target) continue
            val window = (minute - GATE_MINUTES + 1..minute).sumOf { steps[it] ?: 0 }
            val u = if (window > GATE_STEPS) intensity(n.toDouble()) else 0.0
            if (!(u > 0.0)) continue // counts nothing: part of the rest up to the next minute that counts
            pools = step(rest(pools, minute - at - 1), u)
            at = minute
        }
        return target to rest(pools, target - at)
    }

    /** The sensitivity ratio, see the class description. */
    fun ratio(state: State, fastWeight: Double, lateWeight: Double, floor: Double): Double {
        val need = max(0.0, 1.0 - FAST_STRENGTH * fastWeight * (state.fast + state.carry)) / (1.0 + lateWeight * state.late)
        return max(floor, round(min(1.0, need) * 100.0) / 100.0)
    }

    /** The pools and the minute they were last updated through, as kept in the preferences. */
    fun encode(lastMinute: Long, state: State): String = "$lastMinute,${state.fast},${state.carry},${state.late}"

    /** [encode]'s string back, or null if it is empty or malformed. */
    fun decode(stored: String): Pair<Long, State>? {
        val f = stored.split(',')
        if (f.size != 4) return null
        val minute = f[0].toLongOrNull() ?: return null
        val values = f.drop(1).map { it.toDoubleOrNull() ?: return null }
        if (values.any { !(it >= 0.0) || it.isInfinite() }) return null
        return minute to State(values[0], values[1], values[2])
    }
}
