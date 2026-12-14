package app.aaps.plugins.insulin

import android.content.Context
import app.aaps.core.data.iob.Iob
import app.aaps.core.data.model.BS
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.insulin.Insulin
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.extensions.put
import app.aaps.core.objects.extensions.store
import app.aaps.core.validators.preferences.AdaptiveDoublePreference
import app.aaps.plugins.insulin.tsunami.BolusPulses
import app.aaps.plugins.insulin.tsunami.TrafficJamChain
import app.aaps.plugins.insulin.tsunami.TsunamiIobEngineImpl
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * The Lyumjev Compartment Model ("Traffic Jam" in the code): all insulin at the infusion site absorbs from a shared depot,
 * more slowly while more than 5 U wait there, then acts through plasma and effect stages ([TrafficJamChain]). AAPS's
 * IOB, activity and forecast come from the pooled engine ([TsunamiIobEngineImpl]) while this plugin is the active
 * insulin; this class gives a treatment's curve on its own ([iobCalcForTreatment]).
 */
@Singleton
class InsulinLyumjevU100TrafficJamPlugin @Inject constructor(
    private val preferences: Preferences,
    rh: ResourceHelper,
    profileFunction: ProfileFunction,
    rxBus: RxBus,
    aapsLogger: AAPSLogger,
    config: Config,
    hardLimits: HardLimits,
    uiInteraction: UiInteraction
) : InsulinOrefBasePlugin(rh, profileFunction, rxBus, aapsLogger, config, hardLimits, uiInteraction) {

    companion object {

        // Must match TsunamiIobEngineImpl's DIA horizon (8h) - kept separate since that
        // engine constant is private and this preview path is decoupled from the pooled engine.
        private const val TRAFFIC_JAM_HORIZON_MINUTES = 480.0
    }

    override val id get(): Insulin.InsulinType = Insulin.InsulinType.OREF_LYUMJEV_U100_TRAFFIC_JAM
    override val friendlyName get(): String = rh.gs(R.string.lyumjev_U100_Traffic_Jam)

    override fun configuration(): JSONObject =
        JSONObject()
            .put(DoubleKey.InsulinTrafficJamSpeedMultiplier, preferences)
            .put(DoubleKey.InsulinTrafficJamSiteStartSpeed, preferences)
            .put(DoubleKey.InsulinTrafficJamSiteRamp, preferences)
            .put(DoubleKey.InsulinTrafficJamMixing, preferences)
            .put(DoubleKey.InsulinTrafficJamCgmLag, preferences)
            .put(DoubleKey.InsulinTrafficJamPulseSize, preferences)
            .put(DoubleKey.InsulinTrafficJamBolusSpeed, preferences)

    override fun applyConfiguration(configuration: JSONObject) {
        configuration
            .store(DoubleKey.InsulinTrafficJamSpeedMultiplier, preferences)
            .store(DoubleKey.InsulinTrafficJamSiteStartSpeed, preferences)
            .store(DoubleKey.InsulinTrafficJamSiteRamp, preferences)
            .store(DoubleKey.InsulinTrafficJamMixing, preferences)
            .store(DoubleKey.InsulinTrafficJamCgmLag, preferences)
            .store(DoubleKey.InsulinTrafficJamPulseSize, preferences)
            .store(DoubleKey.InsulinTrafficJamBolusSpeed, preferences)
    }

    override fun commentStandardText(): String = rh.gs(R.string.lyumjev_U100_Traffic_Jam)

    override val peak = 45

    /**
     * A treatment on its own, by the model's single-dose curve ([trafficJamPdModelIobCalculation]) instead of the oref
     * curve, up to the model's 8-hour horizon, where its IOB reaches 0; the DIA setting plays no part.
     */
    override fun iobCalcForTreatment(bolus: BS, time: Long, dia: Double): Iob {
        val t = (time - bolus.timestamp) / 1000.0 / 60.0
        return if (bolus.amount == 0.0 || t >= TRAFFIC_JAM_HORIZON_MINUTES) Iob() else trafficJamPdModelIobCalculation(bolus, t)
    }

    /**
     * The isolated single-dose curve, [t] minutes after [bolus], used by the insulin tab's and the profile screen's
     * activity/IOB graphs and by AAPS's per-treatment summation wherever it runs without the pooled engine
     * ([TsunamiIobEngineImpl], through TsunamiAwareIobCobCalculator). The same chain as the engine ([TrafficJamChain]:
     * depot -> plasma -> effect, see there for the fit) for an unpooled, single-bolus case on a settled site (no site
     * age: this path does not know the site) - the engine additionally accounts for pooling with other doses and for
     * the site's age.
     *
     * As in the engine, the depot's rate is re-evaluated every minute from the dose's own live depot mass (the
     * constants are fitted that way), so the curve is tabulated once per (amount, speed) on a 1-min grid and
     * evaluated in between by exact propagation.
     */
    fun trafficJamPdModelIobCalculation(bolus: BS, t: Double): Iob {
        val result = Iob()
        if (bolus.amount <= 0.0) return result

        // Per-patient absorption speed knob (DoubleKey.InsulinTrafficJamSpeedMultiplier, applied to the
        // depot's rate only, as in the engine). The dose interaction does not apply here, except to a bolus's
        // pulses (below): a dose alone is the same at every value. The CGM lag
        // (DoubleKey.InsulinTrafficJamCgmLag, as in the engine: a stage C after the effect stage at 1/lag,
        // reporting kc*C as the activity) does.
        val speedFactor = preferences.get(DoubleKey.InsulinTrafficJamSpeedMultiplier)
        val lagMinutes = preferences.get(DoubleKey.InsulinTrafficJamCgmLag).coerceIn(0.0, 30.0)
        val kc = if (lagMinutes > 0.0) 1.0 / lagMinutes else 0.0

        // As in the engine, the bolus in the pump's pulses ([BolusPulses]), the dose interaction's share of them
        // absorbing as one pool, filled a minute of pulses at a time, and the rest as lone pulses, so a lone bolus
        // depends on the dose interaction. Never for the stock calculator's basal, temp basal and extended bolus parts
        // (isBasalInsulin), which the engine gives one dose a minute.
        if (!bolus.isBasalInsulin) {
            val pulses = BolusPulses(
                preferences.get(DoubleKey.InsulinTrafficJamPulseSize).coerceIn(0.01, 1.0),
                preferences.get(DoubleKey.InsulinTrafficJamBolusSpeed).coerceIn(0.1, 10.0)
            )
            val mixing = preferences.get(DoubleKey.InsulinTrafficJamMixing).coerceIn(0.0, 1.0)
            val now = trafficJamPulsed(bolus.amount, pulses, mixing, speedFactor, kc, t)
            val end = trafficJamPulsed(bolus.amount, pulses, mixing, speedFactor, kc, TRAFFIC_JAM_HORIZON_MINUTES)
            result.activityContrib = now[1]
            result.iobContrib = now[0] - end[0]
            return result
        }

        val grid = trafficJamGrid(bolus.amount, speedFactor, kc)
        val s = trafficJamState(grid, speedFactor, kc, t)

        // Subtract the (small, non-zero) residual right at the gating horizon so IOB reaches
        // exactly zero there instead of a visible cliff where the caller stops calling this at all.
        val h = trafficJamState(grid, speedFactor, kc, TRAFFIC_JAM_HORIZON_MINUTES)

        result.activityContrib = if (kc > 0.0) kc * s[3] else TrafficJamChain.K_EFFECT * s[2]
        result.iobContrib = (s[0] + s[1] + s[2] + s[3]) - (h[0] + h[1] + h[2] + h[3])

        return result
    }

    /**
     * IOB and activity of a bolus of [amount] given in [pulses], [t] minutes after its timestamp: [mixing] of it as one pool
     * ([trafficJamPooledState]), the rest as lone pulses, each of the pulse size's isolated curve, and the pulses still to
     * come on board but not yet active, as in the engine.
     */
    private fun trafficJamPulsed(amount: Double, pulses: BolusPulses, mixing: Double, speedFactor: Double, kc: Double, t: Double): DoubleArray {
        val ke = TrafficJamChain.K_EFFECT
        val chunks = pulses.chunks(amount)
        var iob = 0.0
        var activity = 0.0
        if (mixing > 0.0) {
            val s = trafficJamPooledState(amount, chunks, pulses, speedFactor, kc, t)
            iob += mixing * (s[0] + s[1] + s[2] + s[3])
            activity += mixing * (if (kc > 0.0) kc * s[3] else ke * s[2])
        }
        for (chunk in chunks) {
            val age = t - chunk.offsetMs / 60_000.0
            if (age < 0.0) {
                iob += chunk.amount // not given yet
                continue
            }
            if (mixing == 1.0) continue
            if (chunk.pulses > 0) {
                val s = trafficJamState(trafficJamGrid(pulses.pulseSize, speedFactor, kc), speedFactor, kc, age)
                iob += (1.0 - mixing) * chunk.pulses * (s[0] + s[1] + s[2] + s[3])
                activity += (1.0 - mixing) * chunk.pulses * (if (kc > 0.0) kc * s[3] else ke * s[2])
            }
            if (chunk.extra > 0.0) {
                val s = trafficJamState(trafficJamGrid(chunk.extra, speedFactor, kc), speedFactor, kc, age)
                iob += (1.0 - mixing) * (s[0] + s[1] + s[2] + s[3])
                activity += (1.0 - mixing) * (if (kc > 0.0) kc * s[3] else ke * s[2])
            }
        }
        return doubleArrayOf(iob, activity)
    }

    private data class TrafficJamPooledKey(val amount: Double, val speedFactor: Double, val kc: Double, val pulseSize: Double, val intervalMs: Long)

    /** [trafficJamPooledState]'s tables, the 64 last used. */
    private val trafficJamPooledGrids = object : LinkedHashMap<TrafficJamPooledKey, Array<DoubleArray>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TrafficJamPooledKey, Array<DoubleArray>>?): Boolean = size > 64
    }

    /**
     * (D, X, A, C) [t] minutes after its timestamp of a bolus of [amount] whose [chunks] of pulses all enter one pool, its
     * rate re-evaluated from the pool's depot mass at every whole minute and every chunk, as the engine does with its
     * events: tabulated at whole minutes once per bolus and setting, then the chunks after the last whole minute replayed.
     */
    private fun trafficJamPooledState(
        amount: Double, chunks: List<BolusPulses.Chunk>, pulses: BolusPulses, speedFactor: Double, kc: Double, t: Double
    ): DoubleArray {
        val state = DoubleArray(4)
        if (t < 0.0) return state
        val table = synchronized(trafficJamPooledGrids) {
            trafficJamPooledGrids.getOrPut(TrafficJamPooledKey(amount, speedFactor, kc, pulses.pulseSize, pulses.intervalMs)) {
                val n = TRAFFIC_JAM_HORIZON_MINUTES.toInt() + 1
                val grid = Array(4) { DoubleArray(n) }
                var time = 0.0
                var k = TrafficJamChain.rate(speedFactor, 0.0)
                var next = 0
                for (i in 0 until n) {
                    while (next < chunks.size && chunks[next].offsetMs / 60_000.0 <= i) {
                        val at = chunks[next].offsetMs / 60_000.0
                        trafficJamStep(state, k, kc, at - time)
                        time = at
                        state[0] += chunks[next].amount
                        k = TrafficJamChain.rate(speedFactor, state[0])
                        next++
                    }
                    trafficJamStep(state, k, kc, i - time)
                    time = i.toDouble()
                    k = TrafficJamChain.rate(speedFactor, state[0])
                    for (s in 0..3) grid[s][i] = state[s]
                }
                grid
            }
        }
        val i = min(t.toInt(), table[0].size - 1)
        for (s in 0..3) state[s] = table[s][i]
        var time = i.toDouble()
        var k = TrafficJamChain.rate(speedFactor, state[0])
        for (chunk in chunks) {
            val at = chunk.offsetMs / 60_000.0
            if (at <= i || at > t) continue
            trafficJamStep(state, k, kc, at - time)
            time = at
            state[0] += chunk.amount
            k = TrafficJamChain.rate(speedFactor, state[0])
        }
        trafficJamStep(state, k, kc, t - time)
        return state
    }

    /** [state] (D, X, A, C) propagated by [dt] minutes in place, the depot at [k] ([TrafficJamChain.propagate]). */
    private fun trafficJamStep(state: DoubleArray, k: Double, kc: Double, dt: Double) {
        if (dt <= 0.0) return
        TrafficJamChain.propagate(state[0], state[1], state[2], state[3], k, kc, dt, state)
    }

    /**
     * (D, X, A, C) in U of an isolated dose of [amount] at whole minutes 0..TRAFFIC_JAM_HORIZON_MINUTES, C
     * being the CGM lag stage at rate [kc] (all zero at kc = 0).
     */
    private val trafficJamGrids = object : LinkedHashMap<Triple<Double, Double, Double>, Array<DoubleArray>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<Double, Double, Double>, Array<DoubleArray>>?): Boolean = size > 256
    }

    private fun trafficJamGrid(amount: Double, speedFactor: Double, kc: Double): Array<DoubleArray> = synchronized(trafficJamGrids) {
        trafficJamGrids.getOrPut(Triple(amount, speedFactor, kc)) {
            val n = TRAFFIC_JAM_HORIZON_MINUTES.toInt() + 1
            val d = DoubleArray(n)
            val x = DoubleArray(n)
            val a = DoubleArray(n)
            val c = DoubleArray(n)
            d[0] = amount
            val step = DoubleArray(4)
            for (i in 1 until n) {
                TrafficJamChain.propagate(d[i - 1], x[i - 1], a[i - 1], c[i - 1], TrafficJamChain.rate(speedFactor, d[i - 1]), kc, 1.0, step)
                d[i] = step[0]; x[i] = step[1]; a[i] = step[2]; c[i] = step[3]
            }
            arrayOf(d, x, a, c)
        }
    }

    /** The dose's (D, X, A, C) [t] minutes after it: the grid point at or before [t], then exact propagation. */
    private fun trafficJamState(grid: Array<DoubleArray>, speedFactor: Double, kc: Double, t: Double): DoubleArray {
        if (t <= 0.0) return doubleArrayOf(grid[0][0], 0.0, 0.0, 0.0)
        val i = min(t.toInt(), grid[0].size - 1)
        return DoubleArray(4).also {
            TrafficJamChain.propagate(grid[0][i], grid[1][i], grid[2][i], grid[3][i], TrafficJamChain.rate(speedFactor, grid[0][i]), kc, t - i, it)
        }
    }

    init {
        pluginDescription
            .pluginIcon(R.drawable.ic_insulin)
            .pluginName(R.string.lyumjev_U100_Traffic_Jam)
            .description(R.string.description_insulin_lyumjev_U100_Traffic_Jam)
            .preferencesId(PluginDescription.PREFERENCE_SCREEN)
    }

    override fun addPreferenceScreen(preferenceManager: PreferenceManager, parent: PreferenceScreen, context: Context, requiredKey: String?) {
        if (requiredKey != null) return
        val category = PreferenceCategory(context)
        parent.addPreference(category)
        category.apply {
            key = "insulin_traffic_jam_speed_settings"
            title = rh.gs(R.string.insulin_traffic_jam_speed_settings)
            initialExpandedChildrenCount = 0
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamSpeedMultiplier,
                    dialogMessage = R.string.insulin_traffic_jam_speed_multiplier_summary, title = R.string.insulin_traffic_jam_speed_multiplier_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamSiteStartSpeed,
                    dialogMessage = R.string.insulin_traffic_jam_site_start_speed_summary, title = R.string.insulin_traffic_jam_site_start_speed_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamSiteRamp,
                    dialogMessage = R.string.insulin_traffic_jam_site_ramp_summary, title = R.string.insulin_traffic_jam_site_ramp_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamMixing,
                    dialogMessage = R.string.insulin_traffic_jam_mixing_summary, title = R.string.insulin_traffic_jam_mixing_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamCgmLag,
                    dialogMessage = R.string.insulin_traffic_jam_cgm_lag_summary, title = R.string.insulin_traffic_jam_cgm_lag_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamPulseSize,
                    dialogMessage = R.string.insulin_traffic_jam_pulse_size_summary, title = R.string.insulin_traffic_jam_pulse_size_title
                )
            )
            addPreference(
                AdaptiveDoublePreference(
                    ctx = context, doubleKey = DoubleKey.InsulinTrafficJamBolusSpeed,
                    dialogMessage = R.string.insulin_traffic_jam_bolus_speed_summary, title = R.string.insulin_traffic_jam_bolus_speed_title
                )
            )
        }
    }
}