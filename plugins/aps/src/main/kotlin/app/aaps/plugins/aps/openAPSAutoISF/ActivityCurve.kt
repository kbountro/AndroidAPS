package app.aaps.plugins.aps.openAPSAutoISF

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * The activity monitor's basal and ISF ratios from the phone's step counts, built from exercise physiology. Steps arrive
 * per minute (StepService) and every minute moves three pools:
 *
 *  - [State.fast]: working muscle's own glucose uptake, which needs no insulin and follows the effort within minutes
 *    (Breton 2008's heart-rate term, with its 5-minute response);
 *  - [State.carry]: what of that uptake lingers once the effort stops. It fills while you move and empties over
 *    [CARRY_MINUTES] minutes, so it is all but gone half an hour after: in free-living data the fall in glucose went
 *    with the walking itself and did not go on after it (below);
 *  - [State.late]: the raised insulin sensitivity of the hours after, which builds with the work done and saturates as
 *    the muscle's glycogen to replace runs out (Breton 2008). It empties at a limited pace, as that glycogen is refilled:
 *    at most 1 / [LATE_CLEAR_MINUTES] of its capacity a minute, at half that pace when it holds [LATE_HALF_PACE]. So it
 *    falls by about the same amount every hour and then ends, and a bigger session lasts longer: of what 45 minutes at
 *    intensity 1 leave, 86% is left 3 hours after, 56% after 8, 39% after 11, 6% after 17 and none after 20, while a
 *    30-minute brisk walk is gone within 10 hours and 2 hours at intensity 1 within 35. Held at an insulin level,
 *    adolescents with type 1 diabetes needed more glucose than on a day of rest for 11 hours after 45 minutes of moderate
 *    exercise, falling steadily, and not significantly more from 13 hours after on (Davey 2013; in McMahon 2007, raised
 *    again 6.5 to 11.5 hours after, and not later). A fade by a fixed share, as in Breton 2008 (a 10-hour time
 *    constant), left every session's last 5% for 30 hours, a walk's as a long workout's. How much the late pool raises
 *    the sensitivity is [LATE_SENSITIVITY] per unit, from free-living data (below).
 *
 * The sizes and the carry-over time are refitted on free-living data with step counts: BrisT1D (19 pump users, 12 of
 * them on automated insulin delivery, about 7 months each) and HUPA-UCM (22 people, mostly on injections), as
 * consolidated by MetaboNet, each person's steps run through this curve. The effort part: in daytime stretches without
 * logged carbs in the 3 hours before or boluses in the 2 hours before, of the 8 people on a fixed basal with enough
 * walking, fitted one by one and pooled, glucose fell by [UPTAKE_MGDL_PER_HOUR] mg/dL per hour per unit of the pools
 * (95% interval 38 to 72) with the carry-over time [CARRY_MINUTES] minutes, which fitted better than the 40 minutes
 * before (6 of the 8 people did best with 10 or 15). The recovery part: on nights from midnight to 6, of the 12 people
 * with 30 nights or more, the curve's late pool predicted the overnight glucose (fixed basal) or the insulin delivered
 * (automated delivery) at 0.18 of what a sensitivity rise of 1 per unit predicts, pooled (95% interval -0.23 to 0.59),
 * people differing widely (two needed 2 to 3 times as much, most none), and the nights after the most active days
 * showed no fall in glucose and 6% less insulin.
 *
 * Every minute counts at its own pace, from more than [THRESHOLD_STEPS_PER_MINUTE] steps on: below that, stepping is
 * incidental or sporadic in Tudor-Locke's minute-by-minute cadence bands. Each minute's intensity is spread evenly over
 * it and the [SMOOTHING_MINUTES] - 1 minutes after, so that stop and go (a minute or two at a walking pace, then a pause,
 * as on errands or around the house) moves the pools like the steady walk it adds up to rather than in jolts; the work
 * each minute adds is the same.
 *
 * Every session pours into the same pools, so any number of sessions add up, each on top of what the earlier ones left;
 * the late pool's saturation makes each further session add less, and its limited pace makes a fuller pool take longer
 * to empty: more activity never leaves less recovery, and two sessions can last longer than both alone added up.
 *
 * A workout marked by hand (the automation action "Start workout") counts each of its minutes at its intensity at least:
 * the step counter cannot see a gym session, a ride or a swim. Steps during it count only where they make a minute more
 * intense, so walking between machines adds nothing on top. The longer it runs, the more the pools fill.
 *
 * A workout marked harder than [ADRENALINE_FROM] also raises the adrenaline that has the liver put out glucose for the
 * working muscle: at a basal insulin level, the glucose needed to keep glucose level during exercise rises with the
 * intensity up to a moderate one, then falls, to none at 80% of the aerobic capacity (Shetty 2016). [State.adrenaline]
 * is the share of the muscle's uptake the liver makes up for: none at [ADRENALINE_FROM], all of it from [ADRENALINE_FULL]
 * on. It follows the workout's own intensity within [ADRENALINE_MINUTES] minutes and fades as fast once the workout ends,
 * while the carry-over pool's uptake goes on: the effort part cuts the basal rate after a hard session rather than during
 * it. Steps never raise it: a runner's cadence hardly differs between an easy jog, which lowers glucose, and a hard run.
 *
 * The basal ratio is Breton's glucose equation held flat: the muscle's insulin-free uptake, less what the liver makes
 * up for, takes out part of the insulin need and the raised sensitivity divides what is left,
 *
 *     basal ratio = max(floor, effort / (1 + lateWeight * LATE_SENSITIVITY * late)),
 *     effort = 1 - fastWeight * UPTAKE_MGDL_PER_HOUR * (fast + carry) * (1 - adrenaline) / (basal * ISF), not below 0,
 *
 * rounded to 0.01, so that the last traces of the late pool count as no activity at all. The uptake depends on the
 * effort alone, in glucose; the profile's basal rate times its ISF, what the basal rate clears per hour, only turns it
 * into the share of the basal rate whose insulin it replaces, so the same walk takes the same insulin off at any hour.
 * The settings and the loop's log call its two parts effort (the numerator, from the fast and carry-over pools:
 * [effortPart]) and recovery (the denominator, from the late pool: [recoveryPart]). The loop puts the basal ratio on the
 * basal rate. The ISF ratio, which iobTH takes too, is the recovery part only, max([ISF_RATIO_FLOOR], recovery part),
 * also rounded ([isfRatio]): the effort part is glucose the muscle takes up without insulin, gone within half an hour
 * of stopping, which the cut basal rate already allows for. It makes no unit of insulin work better: while the insulin
 * on board acts for hours, dividing the ISF by it would tell the loop that all that insulin works up to twice as well,
 * and cutting iobTH by it would count the same glucose a second time.
 *
 * The floor setting bounds the basal ratio alone: it limits the cut the curve makes ahead of what the CGM shows, which
 * the effort part asks for on any brisk walk, and 1 leaves the basal rate alone. The ISF ratio has a fixed limit of its
 * own, [ISF_RATIO_FLOOR], so that the floor set for the basal rate neither cuts off the recovery nor lets it go further.
 */
internal object ActivityCurve {

    /** Up to this many steps in a minute stepping is incidental or sporadic (Tudor-Locke's cadence bands): no intensity. */
    const val THRESHOLD_STEPS_PER_MINUTE = 40.0

    /** Time constant of the fast pool, minutes. */
    const val FAST_MINUTES = 5.0

    /** Time constant of the carry-over pool, minutes: refitted on free-living data (see the class description). */
    const val CARRY_MINUTES = 10.0

    /** At intensity 1 the late pool fills toward saturation with this time constant, minutes. */
    const val LATE_DOSE_MINUTES = 90.0

    /**
     * The late pool empties at most 1 / LATE_CLEAR_MINUTES of its capacity a minute: at that pace all of it would take
     * this long, minutes (44 hours). Fitted to the course of the glucose needed after 45 minutes of moderate exercise
     * (Davey 2013); 45 minutes at intensity 1 fill the pool to 0.37.
     */
    const val LATE_CLEAR_MINUTES = 2640.0

    /** The late pool empties at half its pace when it holds this much, so that its last traces fade out within the hour. */
    const val LATE_HALF_PACE = 0.01

    /** The Runge-Kutta steps a minute of the late pool is worked out in ([lateMinute]). */
    private const val LATE_SUBSTEPS = 16

    /**
     * Glucose the working muscle takes up without insulin, mg/dL per hour per unit of the fast and carry-over pools, at
     * fast weight 1: refitted on free-living data (see the class description). It agrees with a meta-analysis of 10
     * structured-exercise studies in type 1 diabetes (García-García 2015): glucose fell 4.4 mmol/L (80 mg/dL) per hour
     * during exercise against rest, on exercise of about 45 minutes at a moderate intensity (1 to 1.2 here), over which
     * the two pools average 1.6 to 1.9, 42 to 50 per unit.
     */
    const val UPTAKE_MGDL_PER_HOUR = 55.0

    /**
     * How much a full late pool raises insulin sensitivity at recovery weight 1: the recovery part is
     * 1 / (1 + lateWeight * LATE_SENSITIVITY * late). Refitted on free-living data (see the class description); recovery
     * weight 5 gives a rise of 1 per unit, the size the clamp studies' course was fitted at.
     */
    const val LATE_SENSITIVITY = 0.2

    /** The pools take the average of this many minutes' intensities: the minute's own and those of the minutes before. */
    const val SMOOTHING_MINUTES = 5

    /** The highest intensity a minute counts: running at 180 steps/min, or a workout marked at its top. */
    const val MAX_INTENSITY = 2.0

    /** Up to this intensity of a workout marked by hand (about 7 METs, hard) the liver makes up for none of the uptake. */
    const val ADRENALINE_FROM = 1.2

    /**
     * From this intensity of a workout marked by hand on (about 9 METs, around 80% of a moderately fit adult's aerobic
     * capacity) the liver makes up for all of the uptake.
     */
    const val ADRENALINE_FULL = 1.6

    /** Time constant of the adrenaline share, rising and fading, minutes. */
    const val ADRENALINE_MINUTES = 5.0

    /**
     * The lowest ISF ratio, whatever the floor setting: insulin counts as at most twice as effective. The late pool
     * saturates below 1, at 0.98 at the top intensity, so the recovery part stays above 0.84 at recovery weight 1, and
     * the limit holds only at the top of the weight's range, 5, after about 4.5 hours at the top intensity.
     */
    const val ISF_RATIO_FLOOR = 0.5

    /** The pools, and [adrenaline]: the share of the uptake (fast + carry) the liver makes up for, 0 to 1. */
    data class State(val fast: Double = 0.0, val carry: Double = 0.0, val late: Double = 0.0, val adrenaline: Double = 0.0)

    /**
     * Intensity of a minute: metabolic rate above rest in units of the vigorous threshold, (METs - 1) / 5, from its
     * cadence (CADENCE-Adults: 100 steps/min is about 3 METs, 130 about 6). 0 up to [THRESHOLD_STEPS_PER_MINUTE], 0.4 at
     * 100, 1 at 130, then 0.02 more per step/min (running), at most 2.
     */
    fun intensity(stepsPerMinute: Double): Double = when {
        !(stepsPerMinute > THRESHOLD_STEPS_PER_MINUTE) -> 0.0
        stepsPerMinute <= 100.0                         -> 0.4 * (stepsPerMinute - THRESHOLD_STEPS_PER_MINUTE) / (100.0 - THRESHOLD_STEPS_PER_MINUTE)
        stepsPerMinute <= 130.0                         -> 0.4 + 0.6 * (stepsPerMinute - 100.0) / 30.0
        else                                            -> min(MAX_INTENSITY, 1.0 + 0.02 * (stepsPerMinute - 130.0))
    }

    /**
     * The share of the uptake the liver makes up for during a workout marked at [workoutIntensity]: 0 up to
     * [ADRENALINE_FROM], rising evenly to 1 at [ADRENALINE_FULL].
     */
    fun adrenalineShare(workoutIntensity: Double): Double {
        val share = (min(MAX_INTENSITY, workoutIntensity) - ADRENALINE_FROM) / (ADRENALINE_FULL - ADRENALINE_FROM)
        return if (share > 0.0) min(1.0, share) else 0.0
    }

    /**
     * The pools after one minute at intensity [u], exact for an even effort over the minute (the late pool to within
     * 1e-9), with the adrenaline share moving toward [adrenalineTarget] ([adrenalineShare] in a workout marked by hand,
     * else 0).
     */
    fun step(state: State, u: Double, adrenalineTarget: Double = 0.0): State {
        val fast = u + (state.fast - u) * exp(-1.0 / FAST_MINUTES)
        val carry = u + (state.carry - u) * exp(-1.0 / CARRY_MINUTES)
        val adrenaline = adrenalineTarget + (state.adrenaline - adrenalineTarget) * exp(-1.0 / ADRENALINE_MINUTES)
        return State(fast, carry, lateMinute(state.late, u), adrenaline)
    }

    /** The pools after [minutes] minutes that count nothing. */
    fun rest(state: State, minutes: Long): State {
        if (minutes <= 0) return state
        val m = minutes.toDouble()
        return State(
            state.fast * exp(-m / FAST_MINUTES), state.carry * exp(-m / CARRY_MINUTES), lateRest(state.late, m),
            state.adrenaline * exp(-m / ADRENALINE_MINUTES)
        )
    }

    /**
     * How fast the late pool changes at intensity [u], per minute: the work fills it, u (1 - late) / [LATE_DOSE_MINUTES],
     * and it empties at its limited pace, late / ([LATE_HALF_PACE] + late) / [LATE_CLEAR_MINUTES].
     */
    private fun lateSlope(late: Double, u: Double): Double =
        u * (1.0 - late) / LATE_DOSE_MINUTES - late / (LATE_HALF_PACE + late) / LATE_CLEAR_MINUTES

    /**
     * The late pool after a minute at intensity [u], in [LATE_SUBSTEPS] Runge-Kutta steps: within 1e-9 of the exact
     * minute, the error largest where the work fills an empty pool.
     */
    private fun lateMinute(late: Double, u: Double): Double {
        val h = 1.0 / LATE_SUBSTEPS
        var l = late
        repeat(LATE_SUBSTEPS) {
            val k1 = lateSlope(l, u)
            val k2 = lateSlope(l + h / 2.0 * k1, u)
            val k3 = lateSlope(l + h / 2.0 * k2, u)
            val k4 = lateSlope(l + h * k3, u)
            l += h / 6.0 * (k1 + 2.0 * k2 + 2.0 * k3 + k4)
        }
        return max(0.0, l)
    }

    /**
     * The late pool after [minutes] that count nothing, exact: at its limited pace it takes ([late] - L + [LATE_HALF_PACE]
     * ln([late] / L)) [LATE_CLEAR_MINUTES] minutes to fall from [late] to L. Solved for x = ln L by Newton's method from
     * ln [late]: [LATE_HALF_PACE] x + e^x rises with x and bends upward, so from at or above the root every step comes
     * closer to it without passing it.
     */
    private fun lateRest(late: Double, minutes: Double): Double {
        if (!(late > 0.0)) return 0.0
        val target = LATE_HALF_PACE * ln(late) + late - minutes / LATE_CLEAR_MINUTES
        var x = ln(late)
        repeat(100) {
            val e = exp(x)
            val step = (LATE_HALF_PACE * x + e - target) / (LATE_HALF_PACE + e)
            x -= step
            if (step < 1e-12) return exp(x)
        }
        return exp(x)
    }

    /**
     * The minute after which [advance] needs the steps when the pools were last updated through [lastMinute]: the
     * [SMOOTHING_MINUTES] - 1 minutes before it still count in the averages of the minutes after it.
     */
    fun neededAfter(lastMinute: Long): Long = lastMinute - (SMOOTHING_MINUTES - 1)

    /**
     * Brings [state], last updated through minute [lastMinute], up to the minute before [currentMinute] (the last
     * complete one) from [minutes]: the completed minutes that have steps, as (minute, steps), from the minute after
     * [neededAfter] on. Minutes that are missing (no steps, or from before the app was running) count as no steps, except
     * the minutes of a workout marked by hand, [workout], which count at [workoutIntensity] at least. Each minute moves
     * the pools at the average intensity of its [SMOOTHING_MINUTES] minutes; minutes already counted are not counted
     * again, but still take part in the averages after them. The adrenaline share moves toward [adrenalineShare] of
     * [workoutIntensity] in the workout's minutes and toward 0 in all others. Returns the new last minute and pools.
     */
    fun advance(
        lastMinute: Long, state: State, currentMinute: Long, minutes: List<Pair<Long, Int>>,
        workout: LongRange = LongRange.EMPTY, workoutIntensity: Double = 0.0
    ): Pair<Long, State> {
        val target = currentMinute - 1
        if (target <= lastMinute) return lastMinute to state
        // each minute's own intensity, where it has one
        val own = HashMap<Long, Double>()
        for ((minute, n) in minutes) {
            if (minute <= neededAfter(lastMinute) || minute > target) continue
            val u = intensity(n.toDouble())
            if (u > 0.0) own[minute] = u
        }
        if (workoutIntensity > 0.0)
            for (minute in max(workout.first, neededAfter(lastMinute) + 1)..min(workout.last, target))
                own[minute] = max(own[minute] ?: 0.0, min(MAX_INTENSITY, workoutIntensity))
        // the minutes to count whose average is above 0: each minute with an intensity and the ones after it in reach
        val moving = sortedSetOf<Long>()
        for (minute in own.keys)
            for (k in 0 until SMOOTHING_MINUTES) if (minute + k in (lastMinute + 1)..target) moving.add(minute + k)
        val workoutAdrenaline = adrenalineShare(workoutIntensity)
        var at = lastMinute
        var pools = state
        for (minute in moving) {
            var sum = 0.0
            for (k in 0 until SMOOTHING_MINUTES) sum += own[minute - k] ?: 0.0
            val adrenalineTarget = if (minute in workout) workoutAdrenaline else 0.0
            pools = step(rest(pools, minute - at - 1), sum / SMOOTHING_MINUTES, adrenalineTarget) // the minutes in between count nothing
            at = minute
        }
        return target to rest(pools, target - at)
    }

    /**
     * The effort part of the ratio: the share of the basal rate left once the insulin the working muscle's uptake replaces
     * is taken off it, 1 - fastWeight * UPTAKE_MGDL_PER_HOUR * (fast + carry) * (1 - adrenaline) / [basalGlucose], not
     * below 0: the uptake less the share of it the liver makes up for in a hard workout. [basalGlucose] is what the basal
     * rate clears, mg/dL per hour: the profile's basal rate (U/h) times its ISF (mg/dL/U). The same uptake is a larger
     * share of a lower basal rate; with no basal rate left to take it off, nothing is left.
     */
    fun effortPart(state: State, fastWeight: Double, basalGlucose: Double): Double {
        val uptake = fastWeight * UPTAKE_MGDL_PER_HOUR * (state.fast + state.carry) * (1.0 - state.adrenaline)
        if (!(uptake > 0.0)) return 1.0
        if (!(basalGlucose > 0.0)) return 0.0
        return max(0.0, 1.0 - uptake / basalGlucose)
    }

    /**
     * The recovery part of the ratio, 1 / (1 + lateWeight * [LATE_SENSITIVITY] * late): the raised insulin sensitivity of
     * the hours after.
     */
    fun recoveryPart(state: State, lateWeight: Double): Double = 1.0 / (1.0 + lateWeight * LATE_SENSITIVITY * state.late)

    /** The basal ratio, not below [floor], the floor setting; see the class description. [basalGlucose] as for [effortPart]. */
    fun ratio(state: State, fastWeight: Double, lateWeight: Double, floor: Double, basalGlucose: Double): Double =
        limited(effortPart(state, fastWeight, basalGlucose) * recoveryPart(state, lateWeight), floor)

    /** The ISF ratio, which iobTH takes too: the recovery part only, not below [ISF_RATIO_FLOOR]; see the class description. */
    fun isfRatio(state: State, lateWeight: Double): Double = limited(recoveryPart(state, lateWeight), ISF_RATIO_FLOOR)

    /**
     * The basal and ISF ratios the activity monitor sets from [state]: the curve's, [ratio] and [isfRatio], while either
     * is below 1, and otherwise [otherwise] for both, the ratio it sets without the curve (inactivity's, or 1). 1 and 1
     * when [otherwise] is null: the monitor sets none (switched off, or a temp target sets the ratio instead). The loop
     * decides with it on every run, and the recorded runs are worked out again with it when a weight or the floor changes
     * (ActivityCurveRuns), so that both give the same.
     */
    fun applied(state: State, basalGlucose: Double, otherwise: Double?, settings: Settings): Pair<Double, Double> {
        if (otherwise == null) return 1.0 to 1.0
        val basal = ratio(state, settings.fastWeight, settings.lateWeight, settings.floor, basalGlucose)
        val isf = isfRatio(state, settings.lateWeight)
        return if (basal < 1.0 || isf < 1.0) basal to isf else otherwise to otherwise
    }

    /** The curve's settings: the effort (fast) weight, 0 to 2, the recovery (late) weight, 0 to 5, and the floor, 0.2 to 1. */
    data class Settings(val fastWeight: Double, val lateWeight: Double, val floor: Double) {

        /** The same settings held to their ranges. */
        fun limited(): Settings = Settings(fastWeight.coerceIn(0.0, 2.0), lateWeight.coerceIn(0.0, 5.0), floor.coerceIn(0.2, 1.0))
    }

    /** [value] rounded to 0.01, at most 1 and not below [floor]. */
    private fun limited(value: Double, floor: Double): Double = max(floor, round(min(1.0, value) * 100.0) / 100.0)

    /** The pools and the minute they were last updated through, as kept in the preferences. */
    fun encode(lastMinute: Long, state: State): String = "$lastMinute,${state.fast},${state.carry},${state.late},${state.adrenaline}"

    /**
     * [encode]'s string back, or null if it is empty or malformed. A string from before the adrenaline share, without
     * it, reads as no adrenaline.
     */
    fun decode(stored: String): Pair<Long, State>? {
        val f = stored.split(',')
        if (f.size != 4 && f.size != 5) return null
        val minute = f[0].toLongOrNull() ?: return null
        val values = f.drop(1).map { it.toDoubleOrNull() ?: return null }
        if (values.any { !(it >= 0.0) || it.isInfinite() }) return null
        val adrenaline = values.getOrElse(3) { 0.0 }
        if (adrenaline > 1.0) return null
        return minute to State(values[0], values[1], values[2], adrenaline)
    }
}
