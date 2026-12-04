package app.aaps.plugins.aps.openAPSAutoISF

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * The activity monitor's sensitivity ratio from the phone's step counts, built from exercise physiology. Steps arrive
 * in 5-minute blocks (StepService) and every block moves three pools:
 *
 *  - [State.fast]: working muscle's own glucose uptake, which needs no insulin and follows the effort within minutes
 *    (Breton 2008's heart-rate term, with its 5-minute response);
 *  - [State.carry]: what of that uptake lingers once the effort stops. It fills while you move and empties over 40
 *    minutes, so it is all but gone 2 hours after (the insulin-independent phase after exercise), and what is left
 *    after a bout grows with its length;
 *  - [State.late]: the raised insulin sensitivity of the hours after, which builds with the work done, saturates as
 *    the muscle's glycogen to replace runs out, and fades over 10 hours (Breton 2008, Dalla Man 2009).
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

    const val BLOCK_MINUTES = 5.0

    /** Below this many steps per minute (a block's average) stepping is incidental and counts as nothing. */
    const val THRESHOLD_STEPS_PER_MINUTE = 40.0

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
     * Intensity of a block: metabolic rate above rest in units of the vigorous threshold, (METs - 1) / 5, from its
     * cadence (CADENCE-Adults: 100 steps/min is about 3 METs, 130 about 6). 0 up to [THRESHOLD_STEPS_PER_MINUTE], 0.4 at
     * 100, 1 at 130, then 0.02 more per step/min (running), at most 2.
     */
    fun intensity(stepsPerMinute: Double): Double = when {
        !(stepsPerMinute > THRESHOLD_STEPS_PER_MINUTE) -> 0.0
        stepsPerMinute <= 100.0                         -> 0.4 * (stepsPerMinute - THRESHOLD_STEPS_PER_MINUTE) / (100.0 - THRESHOLD_STEPS_PER_MINUTE)
        stepsPerMinute <= 130.0                         -> 0.4 + 0.6 * (stepsPerMinute - 100.0) / 30.0
        else                                            -> min(2.0, 1.0 + 0.02 * (stepsPerMinute - 130.0))
    }

    /** The pools after one block with [steps] steps, exact for an even effort over the block. */
    fun step(state: State, steps: Int): State {
        val u = intensity(max(0, steps) / BLOCK_MINUTES)
        val fast = u + (state.fast - u) * exp(-BLOCK_MINUTES / FAST_MINUTES)
        val carry = u + (state.carry - u) * exp(-BLOCK_MINUTES / CARRY_MINUTES)
        // dLate/dt = u (1 - late) / LATE_DOSE_MINUTES - late / LATE_MINUTES
        val k = u / LATE_DOSE_MINUTES + 1.0 / LATE_MINUTES
        val lateTarget = u / LATE_DOSE_MINUTES / k
        val late = lateTarget + (state.late - lateTarget) * exp(-k * BLOCK_MINUTES)
        return State(fast, carry, late)
    }

    /** The pools after [blocks] blocks without steps. */
    fun rest(state: State, blocks: Long): State {
        if (blocks <= 0) return state
        val minutes = blocks * BLOCK_MINUTES
        return State(state.fast * exp(-minutes / FAST_MINUTES), state.carry * exp(-minutes / CARRY_MINUTES), state.late * exp(-minutes / LATE_MINUTES))
    }

    /**
     * Brings [state], last updated through block [lastBlock], up to the block before [currentBlock] (the last complete
     * one) from [blocks], the completed blocks that have steps as (block, steps), oldest first. Blocks in between that
     * are missing (no steps, or from before the app was running) count as rest. Returns the new last block and pools.
     */
    fun advance(lastBlock: Long, state: State, currentBlock: Long, blocks: List<Pair<Long, Int>>): Pair<Long, State> {
        val target = currentBlock - 1
        if (target <= lastBlock) return lastBlock to state
        var at = lastBlock
        var pools = state
        for ((block, steps) in blocks) {
            if (block <= at) continue
            if (block > target) break
            pools = step(rest(pools, block - at - 1), steps)
            at = block
        }
        return target to rest(pools, target - at)
    }

    /** The sensitivity ratio, see the class description. */
    fun ratio(state: State, fastWeight: Double, lateWeight: Double, floor: Double): Double {
        val need = max(0.0, 1.0 - FAST_STRENGTH * fastWeight * (state.fast + state.carry)) / (1.0 + lateWeight * state.late)
        return max(floor, round(min(1.0, need) * 100.0) / 100.0)
    }

    /** The pools and the block they were last updated through, as kept in the preferences. */
    fun encode(lastBlock: Long, state: State): String = "$lastBlock,${state.fast},${state.carry},${state.late}"

    /** [encode]'s string back, or null if it is empty or malformed. */
    fun decode(stored: String): Pair<Long, State>? {
        val f = stored.split(',')
        if (f.size != 4) return null
        val block = f[0].toLongOrNull() ?: return null
        val values = f.drop(1).map { it.toDoubleOrNull() ?: return null }
        if (values.any { !(it >= 0.0) || it.isInfinite() }) return null
        return block to State(values[0], values[1], values[2])
    }
}
