package app.aaps.plugins.aps.openAPSAutoISF

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * The activity monitor's effort and ratios from the phone's step counts, built from exercise physiology: the working
 * muscle's insulin-free glucose uptake, which the loop counts as insulin activity (EffortAccounting), and the basal and
 * ISF ratios of the raised insulin sensitivity after. Steps arrive per minute (StepService) and every minute moves three
 * pools:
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
 * while the carry-over pool's uptake goes on: the uptake comes after a hard session rather than during it. Steps never
 * raise it: a runner's cadence hardly differs between an easy jog, which lowers glucose, and a hard run.
 *
 * The settings and the loop's log call the curve's two parts effort (from the fast and carry-over pools) and recovery
 * (from the late pool). The effort part is the muscle's insulin-free uptake, less what the liver makes up for
 * ([effortUptake]):
 *
 *     uptake = fastWeight * UPTAKE_MGDL_PER_HOUR * (fast + carry) * (1 - adrenaline), mg/dL per hour.
 *
 * That is the uptake in blood. The steps are counted as they are taken, but the glucose they take up reaches the sensor
 * a CGM lag later, so a further stage carries the uptake through the same lag the insulin model's own activity goes
 * through ([State.seen], [effortSeen], the setting DoubleKey.InsulinTrafficJamCgmLag). Without it the uptake would be
 * taken off the deviations before the readings it explains arrive: at the default 8 minutes, 10 minutes into a brisk
 * 30-minute walk the uptake in blood runs 2.0 mg/dL per 5-minute step ahead of what the CGM shows, against 5.3 mg/dL a
 * step at the walk's own peak, and 9 minutes after it ends the same uptake runs 1.7 behind. A lag moves glucose, it
 * neither creates nor destroys it: the two come to the same total over the walk and the hours after.
 *
 * The loop counts the uptake it shows as insulin activity, now and in its predictions, rather than as a cut in the basal
 * rate (EffortAccounting): basal held back now acts an hour and more later, while the uptake comes and goes with the
 * effort itself. It makes no unit of insulin work better either: the insulin on board acts for hours, so dividing the ISF
 * by it would tell the loop that all that insulin works up to twice as well, and cutting iobTH by it would count the same
 * glucose a second time. Its forecast is the pools' own course if the activity stopped now ([effortForecast]): no
 * intensity from the next minute on, the minutes still in the 5-minute average fed in, the adrenaline share fading.
 * After a quarter of an hour or more of steady movement, the pools leave 9.5 minutes' worth of the uptake of the moment
 * to come, (5 + 10) / 2 + 2: half of the uptake empties with the fast pool's 5 minutes and half with the carry-over
 * pool's 10, and the average still holds 2 minutes' worth of the last minutes' intensity. Both pools lose a fixed share a
 * minute, so how full they are does not change it. The CGM lag adds its own 8 minutes on top, since what the sensor has
 * yet to show is glucose the muscle has already taken: 18 minutes' worth in all.
 *
 * Whether the monitor applies the curve at all asks whether the body is moving, which is a fact about the body, so that
 * test reads the pools themselves ([moving]), with no lag and no weight; what is taken off the deviations and predicted is
 * what the CGM shows.
 *
 * The recovery part, 1 / (1 + lateWeight * LATE_SENSITIVITY * late) ([recoveryPart]), is the raised insulin sensitivity
 * of the hours after. The recovery ratio is that part, not below [RATIO_FLOOR] and rounded to 0.01 so that the late
 * pool's last traces count as no activity at all ([ratio]). One ratio serves the basal rate, the ISF and iobTH alike: it
 * states how much less insulin the body needs, and a ratio of the basal rate is how the loop holds that insulin back.
 * They were once two, with a floor setting of its own on the basal rate, from when the effort part cut the basal too;
 * with the effort counted as insulin activity instead, only the recovery is left and there is nothing to tell apart.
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

    /**
     * How far [effortForecast] looks ahead, minutes: past the loop's 4 hours of predictions, and long enough for any
     * uptake to be gone (the carry-over pool keeps e^-36 of it).
     */
    const val FORECAST_MINUTES = 360

    /** How many minutes of a rest the CGM stage is taken a minute at a time ([rest]); past it the uptake is spent. */
    const val SEEN_REST_MINUTES = 240L

    /**
     * The longest the effort is taken to carry on, minutes, whatever the setting or a marked workout's own end says: beyond
     * it the insulin the uptake stands for would dwarf what a loop run can act on.
     */
    const val CARRY_ON_MAX_MINUTES = 60

    /**
     * From this much in the fast and carry-over pools on, the body counts as moving ([moving]). The pools fade without
     * ever reaching 0; a hundredth of a unit is what a single minute of slow walking leaves after half an hour, and takes
     * up less than 0.05 mg/dL in 5 minutes.
     */
    const val MOVING_POOLS = 0.01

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
     * The lowest recovery ratio: insulin counts as at most twice as effective. The late pool
     * saturates below 1, at 0.98 at the top intensity, so the recovery part stays above 0.84 at recovery weight 1, and
     * the limit holds only at the top of the weight's range, 5, after about 4.5 hours at the top intensity.
     */
    const val RATIO_FLOOR = 0.5

    /**
     * The pools; [adrenaline], the share of the uptake (fast + carry) the liver makes up for, 0 to 1; and [seen], that
     * uptake as the CGM shows it, in the same units as fast + carry. Steps are counted as they are taken, while the fall
     * in glucose they cause reaches the sensor a CGM lag later, so the loop compares a BGI that holds the uptake against
     * readings that do not hold it yet. [seen] is one more first-order stage on the uptake, as the insulin chain's own
     * CGM stage is on insulin activity (TrafficJamChain in plugins/insulin), so that both sides of a deviation are what
     * the sensor can show.
     */
    data class State(
        val fast: Double = 0.0, val carry: Double = 0.0, val late: Double = 0.0, val adrenaline: Double = 0.0,
        val seen: Double = 0.0
    )

    /** The uptake of [state] as it stands in blood, in pool units: what the CGM has yet to show ([State.seen]). */
    private fun inBlood(state: State) = (state.fast + state.carry) * (1.0 - state.adrenaline)

    /** [seen] after a minute in which the uptake ended at [raw], with a CGM lag of [cgmLag] minutes. */
    private fun seenMinute(seen: Double, raw: Double, cgmLag: Double): Double =
        if (cgmLag > 0.0) raw + (seen - raw) * exp(-1.0 / cgmLag) else raw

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
    fun step(state: State, u: Double, adrenalineTarget: Double = 0.0, cgmLag: Double): State {
        val fast = u + (state.fast - u) * exp(-1.0 / FAST_MINUTES)
        val carry = u + (state.carry - u) * exp(-1.0 / CARRY_MINUTES)
        val adrenaline = adrenalineTarget + (state.adrenaline - adrenalineTarget) * exp(-1.0 / ADRENALINE_MINUTES)
        val moved = State(fast, carry, lateMinute(state.late, u), adrenaline)
        return moved.copy(seen = seenMinute(state.seen, inBlood(moved), cgmLag))
    }

    /**
     * The pools after [minutes] minutes that count nothing. The CGM stage is taken a minute at a time, as [step] takes it,
     * since its input is the falling uptake rather than a constant; past [SEEN_REST_MINUTES] the uptake is spent and only
     * the stage's own decay is left.
     */
    fun rest(state: State, minutes: Long, cgmLag: Double): State {
        if (minutes <= 0) return state
        val m = minutes.toDouble()
        val rested = State(
            state.fast * exp(-m / FAST_MINUTES), state.carry * exp(-m / CARRY_MINUTES), lateRest(state.late, m),
            state.adrenaline * exp(-m / ADRENALINE_MINUTES)
        )
        var seen = state.seen
        val stepped = minOf(minutes, SEEN_REST_MINUTES)
        for (k in 1..stepped) {
            val raw = (state.fast * exp(-k / FAST_MINUTES) + state.carry * exp(-k / CARRY_MINUTES)) *
                (1.0 - state.adrenaline * exp(-k / ADRENALINE_MINUTES))
            seen = seenMinute(seen, raw, cgmLag)
        }
        if (minutes > stepped && cgmLag > 0.0) seen *= exp(-(m - stepped) / cgmLag)
        return rested.copy(seen = if (minutes > stepped && cgmLag <= 0.0) inBlood(rested) else seen)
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

    /** A workout marked by hand as the curve counts it: each of its [minutes] at [intensity] at least. */
    data class Workout(val minutes: LongRange, val intensity: Double)

    /**
     * Brings [state], last updated through minute [lastMinute], up to the minute before [currentMinute] (the last
     * complete one) from [minutes]: the completed minutes that have steps, as (minute, steps), from the minute after
     * [neededAfter] on. Minutes that are missing (no steps, or from before the app was running) count as no steps, except
     * the minutes of the workouts marked by hand, [workouts], which count at their intensity at least (at the highest of
     * them, should two overlap). Each minute moves the pools at the average intensity of its [SMOOTHING_MINUTES] minutes;
     * minutes already counted are not counted again, but still take part in the averages after them. The adrenaline
     * share moves toward [adrenalineShare] of the workout's intensity in a workout's minutes and toward 0 in all others.
     * Returns the new last minute and pools.
     */
    fun advance(
        lastMinute: Long, state: State, currentMinute: Long, minutes: List<Pair<Long, Int>>, cgmLag: Double, workouts: List<Workout>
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
        val counted = workouts.filter { it.intensity > 0.0 }
        for (workout in counted)
            for (minute in max(workout.minutes.first, neededAfter(lastMinute) + 1)..min(workout.minutes.last, target))
                own[minute] = max(own[minute] ?: 0.0, min(MAX_INTENSITY, workout.intensity))
        // the minutes to count whose average is above 0: each minute with an intensity and the ones after it in reach
        val moving = sortedSetOf<Long>()
        for (minute in own.keys)
            for (k in 0 until SMOOTHING_MINUTES) if (minute + k in (lastMinute + 1)..target) moving.add(minute + k)
        var at = lastMinute
        var pools = state
        for (minute in moving) {
            var sum = 0.0
            for (k in 0 until SMOOTHING_MINUTES) sum += own[minute - k] ?: 0.0
            val adrenalineTarget = counted.filter { minute in it.minutes }.maxOfOrNull { adrenalineShare(it.intensity) } ?: 0.0
            // the minutes in between count nothing
            pools = step(rest(pools, minute - at - 1, cgmLag), sum / SMOOTHING_MINUTES, adrenalineTarget, cgmLag)
            at = minute
        }
        return target to rest(pools, target - at, cgmLag)
    }

    /** [advance] with one workout marked by hand, [workout], at [workoutIntensity]; none when that is 0. */
    fun advance(
        lastMinute: Long, state: State, currentMinute: Long, minutes: List<Pair<Long, Int>>,
        cgmLag: Double, workout: LongRange = LongRange.EMPTY, workoutIntensity: Double = 0.0
    ): Pair<Long, State> =
        advance(lastMinute, state, currentMinute, minutes, cgmLag, listOf(Workout(workout, workoutIntensity)))

    /**
     * The effort part: the working muscle's insulin-free glucose uptake, mg/dL per hour, fastWeight *
     * [UPTAKE_MGDL_PER_HOUR] * (fast + carry) * (1 - adrenaline), less the share of it the liver makes up for in a hard
     * workout. The loop counts it as insulin activity (EffortAccounting); see the class description.
     */
    fun effortUptake(state: State, fastWeight: Double): Double = max(0.0, fastWeight * UPTAKE_MGDL_PER_HOUR * inBlood(state))

    /**
     * The uptake as the CGM shows it, mg/dL per hour ([State.seen]): what a BGI compared against readings may hold. It is
     * [effortUptake] a CGM lag later, so it lags the steps at the start of a bout and runs on after they stop, and over a
     * whole bout the two carry the same glucose.
     */
    fun effortSeen(state: State, fastWeight: Double): Double = max(0.0, fastWeight * UPTAKE_MGDL_PER_HOUR * state.seen)

    /**
     * The intensities of the [SMOOTHING_MINUTES] - 1 minutes through [lastMinute], oldest first, which still count in
     * the averages of the minutes after it: from [minutes], the completed minutes that have steps, as (minute, steps), and
     * the minutes of the workouts marked by hand, [workouts], at their intensity at least, as [advance] counts them.
     */
    fun pendingIntensities(lastMinute: Long, minutes: List<Pair<Long, Int>>, workouts: List<Workout>): DoubleArray {
        val first = lastMinute - (SMOOTHING_MINUTES - 2)
        val own = DoubleArray(SMOOTHING_MINUTES - 1)
        for ((minute, n) in minutes) if (minute in first..lastMinute) own[(minute - first).toInt()] = intensity(n.toDouble())
        for (workout in workouts) {
            if (!(workout.intensity > 0.0)) continue
            for (minute in max(workout.minutes.first, first)..min(workout.minutes.last, lastMinute)) {
                val i = (minute - first).toInt()
                own[i] = max(own[i], min(MAX_INTENSITY, workout.intensity))
            }
        }
        return own
    }

    /** [pendingIntensities] with one workout marked by hand, [workout], at [workoutIntensity]; none when that is 0. */
    fun pendingIntensities(
        lastMinute: Long, minutes: List<Pair<Long, Int>>, workout: LongRange = LongRange.EMPTY, workoutIntensity: Double = 0.0
    ): DoubleArray = pendingIntensities(lastMinute, minutes, listOf(Workout(workout, workoutIntensity)))

    /**
     * The effort part's uptake as the CGM shows it ([effortSeen]), mg/dL per hour, now (index 0, from [state]) and each
     * minute after, up to [minutes] minutes ahead, which is what the loop's BGI and insulin on board can hold: the uptake
     * in blood runs [cgmLag] minutes ahead of it. The effort carries on at the last minute's intensity for [carryOn]
     * minutes and then stops,
     * while [pending], the intensities of the last minutes ([pendingIntensities]), still counts in the 5-minute averages,
     * and the adrenaline share fades. The fast and carry-over pools move as [step] moves them; the late pool takes no part
     * in the uptake.
     *
     * With [carryOn] 0 the forecast is the pools' own course if the activity stopped this minute, which leaves 9.5 minutes'
     * worth of the uptake of the moment still to come. That is the accounting: what the pools already hold. It is not what
     * the loop should predict, since a bout under way usually has minutes left to run, and it left the loop with a third of
     * the fall that reaches it through a deviation today. In 17,265 movement bouts of 41 people in BrisT1D and HUPA-UCM,
     * the mean remaining duration of a bout above 110 steps a minute was 19 minutes and hardly moved with how long it had
     * already run (18.4 minutes at 5 minutes elapsed, 19.9 at 20, 19.8 at 45), so a constant is the measured answer for the
     * intensities whose uptake matters. Only slow stepping lengthens as it goes (12.5 + 0.28 per minute elapsed), and there
     * the uptake is small in any case. A workout marked by hand states its own end instead, which is better than any
     * average, so the caller passes what is left of it.
     */
    fun effortForecast(
        state: State, pending: DoubleArray, fastWeight: Double, cgmLag: Double, carryOn: Int = 0,
        minutes: Int = FORECAST_MINUTES
    ): DoubleArray {
        val out = DoubleArray(minutes + 1)
        val keepFast = exp(-1.0 / FAST_MINUTES)
        val keepCarry = exp(-1.0 / CARRY_MINUTES)
        val keepAdrenaline = exp(-1.0 / ADRENALINE_MINUTES)
        var fast = state.fast
        var carry = state.carry
        var adrenaline = state.adrenaline
        var seen = state.seen
        out[0] = effortSeen(state, fastWeight)
        // the effort carrying on: the last minute's intensity for carryOn minutes past the pending ones
        val ahead = if (carryOn > 0 && pending.isNotEmpty()) DoubleArray(carryOn) { pending.last() } else DoubleArray(0)
        for (k in 1..minutes) {
            // minute k's average holds the minutes k - 4 to k from now: the pending ones, then those it carries on for
            var sum = 0.0
            for (j in 0 until SMOOTHING_MINUTES) {
                val p = pending.size - 1 + k - j
                if (p in 0 until pending.size) sum += pending[p]
                else if (p >= pending.size && p - pending.size < ahead.size) sum += ahead[p - pending.size]
            }
            val u = sum / SMOOTHING_MINUTES
            fast = u + (fast - u) * keepFast
            carry = u + (carry - u) * keepCarry
            adrenaline *= keepAdrenaline
            seen = seenMinute(seen, (fast + carry) * (1.0 - adrenaline), cgmLag)
            out[k] = max(0.0, fastWeight * UPTAKE_MGDL_PER_HOUR * seen)
        }
        return out
    }

    /**
     * The recovery part, 1 / (1 + lateWeight * [LATE_SENSITIVITY] * late): the raised insulin sensitivity of the hours
     * after.
     */
    fun recoveryPart(state: State, lateWeight: Double): Double = 1.0 / (1.0 + lateWeight * LATE_SENSITIVITY * state.late)

    /**
     * The recovery ratio, which the basal rate, the ISF and iobTH all take: the recovery part, not below [RATIO_FLOOR],
     * rounded to 0.01; see the class description.
     */
    fun ratio(state: State, lateWeight: Double): Double = limited(recoveryPart(state, lateWeight), RATIO_FLOOR)

    /**
     * The recorded runs' pools with the CGM stage worked out again at [cgmLag], oldest first: [runs], each a time in
     * milliseconds and the pools recorded then, at most one every 5 minutes. The stage is stepped a minute at a time over
     * the uptake in blood taken to move evenly between one run's pools and the next, which is what the loop's own stage
     * saw to within a few tenths of a mg/dL per hour -- the curve's input is already a 5-minute average, so little happens
     * between two runs that the pools at their ends do not show. The sensor is taken as caught up with the pools where the
     * record starts, as it is for a state stored before the stage existed. Nothing is stored: the recorded stage stays as
     * the loop saw it, with the lag in force then, and this works it out afresh whenever the recorded runs are used again.
     */
    fun reseen(runs: List<Pair<Long, State>>, cgmLag: Double): List<State> {
        if (runs.isEmpty()) return emptyList()
        val out = ArrayList<State>(runs.size)
        var seen = inBlood(runs[0].second)
        out.add(runs[0].second.copy(seen = seen))
        for (i in 1 until runs.size) {
            val (fromTime, from) = runs[i - 1]
            val (toTime, to) = runs[i]
            val gap = ((toTime - fromTime) / 60_000L).coerceAtLeast(1L)
            val b0 = inBlood(from)
            val b1 = inBlood(to)
            // over a gap longer than the stage can remember nothing of the way between the two is left in it, whatever it
            // was: the sensor has caught up with the later pools
            if (gap > SEEN_REST_MINUTES) seen = b1
            else for (k in 1..gap.toInt()) seen = seenMinute(seen, b0 + (b1 - b0) * k / gap.toInt(), cgmLag)
            out.add(to.copy(seen = seen))
        }
        return out
    }

    /**
     * Whether the body is moving: the fast and carry-over pools hold [MOVING_POOLS] or more, less what the liver makes up
     * for. This is a movement test, not a measure of glucose: it reads the pools, which follow the step counter at once,
     * so it takes no CGM lag and no weight -- the lag belongs on the glucose the sensor has to show, and the weight on how
     * much that glucose is worth. It decides nothing about how much is counted, only whether [applied] may call a moving
     * body inactive, which it could otherwise do for one run at the very start of a bout, before the recovery part has
     * built enough to round below 1 (about 6 minutes into a brisk walk).
     */
    fun moving(state: State): Boolean = inBlood(state) >= MOVING_POOLS

    /**
     * The ratio the activity monitor sets from [state]: the curve's [ratio] while it is below 1 or the body is [moving],
     * and otherwise [otherwise], the ratio it sets without the curve (inactivity's, or 1). 1 when [otherwise] is null: the
     * monitor sets none (switched off, or a temp target sets the ratio instead). The loop decides with it on every run,
     * and the recorded runs are worked out again with it when a weight or the CGM lag changes (ActivityCurveRuns), so that
     * both give the same.
     */
    fun applied(state: State, otherwise: Double?, settings: Settings): Double {
        if (otherwise == null) return 1.0
        val ratio = ratio(state, settings.lateWeight)
        return if (ratio < 1.0 || moving(state)) ratio else otherwise
    }

    /**
     * The uptake the loop counts from [state] ([effortSeen], what the CGM shows): none where the monitor sets nothing ([otherwise] null:
     * switched off, or a temp target sets the ratio instead), as [applied] sets no ratio there.
     */
    fun appliedEffort(state: State, otherwise: Double?, settings: Settings): Double =
        if (otherwise == null) 0.0 else effortSeen(state, settings.fastWeight)

    /** As [appliedEffort], for what the muscle was taking up then ([effortUptake]), which the graph draws beside it. */
    fun appliedInBlood(state: State, otherwise: Double?, settings: Settings): Double =
        if (otherwise == null) 0.0 else effortUptake(state, settings.fastWeight)

    /** The curve's settings: the effort (fast) weight, 0 to 2, and the recovery (late) weight, 0 to 5. */
    data class Settings(val fastWeight: Double, val lateWeight: Double) {

        /** The same settings held to their ranges. */
        fun limited(): Settings = Settings(fastWeight.coerceIn(0.0, 2.0), lateWeight.coerceIn(0.0, 5.0))
    }

    /** [value] rounded to 0.01, at most 1 and not below [floor]. */
    private fun limited(value: Double, floor: Double): Double = max(floor, round(min(1.0, value) * 100.0) / 100.0)

    /** The pools and the minute they were last updated through, as kept in the preferences. */
    fun encode(lastMinute: Long, state: State): String =
        "$lastMinute,${state.fast},${state.carry},${state.late},${state.adrenaline},${state.seen}"

    /**
     * [encode]'s string back, or null if it is empty or malformed. A string from before the adrenaline share, without
     * it, reads as no adrenaline.
     */
    fun decode(stored: String): Pair<Long, State>? {
        val f = stored.split(',')
        if (f.size !in 4..6) return null
        val minute = f[0].toLongOrNull() ?: return null
        val values = f.drop(1).map { it.toDoubleOrNull() ?: return null }
        if (values.any { !(it >= 0.0) || it.isInfinite() }) return null
        val adrenaline = values.getOrElse(3) { 0.0 }
        if (adrenaline > 1.0) return null
        val pools = State(values[0], values[1], values[2], adrenaline)
        // a state stored before the CGM stage, without it, reads as a sensor that has caught up with the uptake
        return minute to pools.copy(seen = values.getOrElse(4) { inBlood(pools) })
    }
}
