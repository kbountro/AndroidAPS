// kbountro: Changes: 
// 1. New interpolate polygon.
// 2. dura_ISF is multiplied universally with pp and accel weights

package app.aaps.plugins.aps.openAPSAutoISF

import android.content.Context
import android.content.Intent
import android.icu.util.Calendar
import androidx.collection.LongSparseArray
import androidx.collection.forEach
import androidx.core.net.toUri
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import app.aaps.core.data.aps.SMBDefaults
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.AIV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SC
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.ActivityCurveHistory
import app.aaps.core.interfaces.aps.ActivityEffortHistory
import app.aaps.core.interfaces.aps.ActivityMultiplierHistory
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.DuraIsfStart
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusAutoIsf
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.automation.AutomationStateInterface
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.profiling.Profiler
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.interfaces.rx.events.EventActivityWorkoutsChanged
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.IntentKey
import app.aaps.core.keys.LongKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.extensions.getPassedDurationToTimeInMinutes
import app.aaps.core.objects.extensions.plannedRemainingMinutes
import app.aaps.core.objects.extensions.put
import app.aaps.core.objects.extensions.store
import app.aaps.core.objects.extensions.target
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.utils.MidnightUtils
import app.aaps.core.validators.preferences.AdaptiveDoublePreference
import app.aaps.core.validators.preferences.AdaptiveIntPreference
import app.aaps.core.validators.preferences.AdaptiveIntentPreference
import app.aaps.core.validators.preferences.AdaptiveSwitchPreference
import app.aaps.core.validators.preferences.AdaptiveUnitPreference
import app.aaps.plugins.aps.OpenAPSFragment
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.events.EventResetOpenAPSGui
import app.aaps.plugins.aps.openAPSSMB.PhoneMovementDetector
import app.aaps.plugins.aps.openAPSSMB.StepService
import com.google.gson.Gson
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import org.json.JSONObject
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.milliseconds

@Singleton
open class OpenAPSAutoISFPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    private val rxBus: RxBus,
    private val constraintsChecker: ConstraintsChecker,
    rh: ResourceHelper,
    private val profileFunction: ProfileFunction,
    private val profileUtil: ProfileUtil,
    private val config: Config,
    private val activePlugin: ActivePlugin,
    private val iobCobCalculator: IobCobCalculator,
    private val hardLimits: HardLimits,
    private val preferences: Preferences,
    protected val dateUtil: DateUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val persistenceLayer: PersistenceLayer,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val bgQualityCheck: BgQualityCheck,
    private val uiInteraction: UiInteraction,
    private val determineBasalAutoISF: DetermineBasalAutoISF,
    private val profiler: Profiler,
    private val glucoseStatusCalculatorAutoIsf: GlucoseStatusCalculatorAutoIsf,
    private val apsResultProvider: Provider<APSResult>
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.APS)
        .fragmentClass(OpenAPSFragment::class.java.name)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_generic_icon)
        .pluginName(R.string.openaps_auto_isf)
        .shortName(R.string.autoisf_shortname)
        .preferencesId(PluginDescription.PREFERENCE_SCREEN)
        .preferencesVisibleInSimpleMode(false)
        .showInList { config.APS && config.isEngineeringMode() && config.isDev() }
        .description(R.string.description_auto_isf),
    aapsLogger, rh
), APS, PluginConstraints {

    @Inject lateinit var automationStateService: AutomationStateInterface
    @Inject lateinit var activityMultiplierHistory: ActivityMultiplierHistory
    @Inject lateinit var activityCurveHistory: ActivityCurveHistory
    @Inject lateinit var activityEffortHistory: ActivityEffortHistory
    @Inject lateinit var context: Context
    @Inject lateinit var aapsSchedulers: AapsSchedulers

    /** What the activity curve gave each loop run, to work the ratio histories out again when its settings change. */
    internal val activityCurveRuns = ActivityCurveRuns(preferences)

    /** Held while a loop run records its activity ratios and while they are worked out again, so that neither cuts into the other. */
    private val activityHistoryLock = Any()

    /** What the activity curve gave the latest activity monitor run ([activityMonitor]), for the loop run to record. */
    @Volatile internal var lastCurveRun: ActivityCurveRuns.Run? = null
        private set

    /**
     * How many times the curve has been worked out again after a workout changed ([reworkActivityFrom]), and how many
     * times it had been when the latest activity monitor run brought the pools up to date: a loop run that sees the two
     * differ when it records has the pools of a curve that has since been worked out again, and has its own run worked
     * out again too. Both under [activityHistoryLock].
     */
    private var curveReworks = 0L
    private var curveReworksAtMonitor = 0L

    /**
     * The effort part's uptake now and each minute ahead if the activity stopped now (ActivityCurve.effortForecast), mg/dL
     * per hour, as the latest activity monitor run worked it out for the loop to count; null where the monitor set
     * nothing (switched off, or a high temp target).
     */
    @Volatile internal var lastEffortForecast: DoubleArray? = null
        private set

    /** What the muscle was taking up at the last run, mg/dL per hour, for the record the Physical activity graph draws. */
    @Volatile internal var lastEffortInBlood: Double = 0.0
        private set

    // last values
    override var lastAPSRun: Long = 0
    override val algorithm = APSResult.Algorithm.AUTO_ISF
    override var lastAPSResult: APSResult? = null
    private var consoleError = mutableListOf<String>()
    private var consoleLog = mutableListOf<String>()
    val autoIsfVersion = "3.2.0"
    val autoIsfWeights; get() = preferences.get(BooleanKey.ApsUseAutoIsfWeights)
    private val autoISF_max; get() = preferences.get(DoubleKey.ApsAutoIsfMax)
    private val autoISF_min; get() = preferences.get(DoubleKey.ApsAutoIsfMin)
    private val bgAccel_ISF_weight; get() = preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)
    private val bgBrake_ISF_weight; get() = preferences.get(DoubleKey.ApsAutoIsfBgBrakeWeight)
    private val pp_ISF_weight; get() = preferences.get(DoubleKey.ApsAutoIsfPpWeight)
    private val lower_ISFrange_weight; get() = preferences.get(DoubleKey.ApsAutoIsfLowBgWeight)
    private val higher_ISFrange_weight; get() = preferences.get(DoubleKey.ApsAutoIsfHighBgWeight)
    private val dura_ISF_weight; get() = preferences.get(DoubleKey.ApsAutoIsfDuraWeight)
    private val smb_delivery_ratio; get() = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatio)
    private val smb_delivery_ratio_min; get() = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMin)
    private val smb_delivery_ratio_max; get() = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMax)
    private val smb_delivery_ratio_bg_range
        get() = if (preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange) < 10.0) preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange) * GlucoseUnit.MMOLL_TO_MGDL else preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange)
    val smbMaxRangeExtension; get() = preferences.get(DoubleKey.ApsAutoIsfSmbMaxRangeExtension)
    private val enableSMB_EvenOn_OddOff_always; get() = preferences.get(BooleanKey.ApsAutoIsfSmbOnEvenTarget) // for profile target
    val iobThresholdPercent; get() = preferences.get(IntKey.ApsAutoIsfIobThPercent)
    private val exerciseMode; get() = SMBDefaults.exercise_mode
    private val highTemptargetRaisesSensitivity; get() = preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens)
    val mgdlHalfBasalExerciseTarget;  get() = preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget) * if (profileFunction.getUnits() == GlucoseUnit.MMOL) GlucoseUnit.MMOLL_TO_MGDL else 1.0
    val normalTarget = Constants.NORMAL_TARGET_MGDL
    val calibrationDuration = preferences.get(IntKey.FslCalibrationDuration)
    private val minutesClass; get() = if (preferences.get(IntKey.ApsMaxSmbFrequency) == 1) 6L else 30L  // ga-zelle: later get correct 1 min CGM flag from glucoseStatus ? ... or from apsResults?
    private val disposable = CompositeDisposable()
    // create array for key AutoISF results with defaults
    var autoIsfValues = AIV(
        timestamp = 0L,
        acceIsf = 1.0,
        bgIsf =  1.0,
        ppIsf = 1.0,
        driftIsf = 1.0,
        duraIsf = 1.0,
        finalIsf = 1.0,
        iobThEffective = 0.0
    )
    // Activity detection (steps)
    private val recentSteps5Minutes ; get() = StepService.getRecentStepCount5Min()
    private val recentSteps10Minutes; get() = StepService.getRecentStepCount10Min()
    private val recentSteps15Minutes; get() = StepService.getRecentStepCount15Min()
    private val recentSteps30Minutes; get() = StepService.getRecentStepCount30Min()
    private val recentSteps60Minutes; get() = StepService.getRecentStepCount60Min()
    private val phone_moved; get() = PhoneMovementDetector.phoneMoved()

    /** The watch's steps per minute, kept for the activity curve while this plugin runs. */
    private val watchStepsDisposable = CompositeDisposable()

    /** Whether this app start has filled in the activity histories' first two days ([backfillActivityHistory]). */
    private var activityHistoryBackfilled = false

    /** The activity curve's settings, watched while this plugin runs. */
    private val activitySettingsDisposable = CompositeDisposable()

    override fun onStart() {
        super.onStart()
        watchStepsDisposable += rxBus
            .toObservable(EventData.ActionStepsRate::class.java)
            .subscribe({ StepService.recordWatchMinutes(it.lastMinute, it.minuteSteps) }, { aapsLogger.error(LTag.APS, "Watch steps", it) })
        // A weight or the floor changed: the last two days of activity ratios, and the insulin on board, follow it
        activitySettingsDisposable += rxBus
            .toObservable(EventPreferenceChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({
                           if (it.isChanged(DoubleKey.ActivityFastWeight.key) || it.isChanged(DoubleKey.ActivityLateWeight.key) ||
                               it.isChanged(DoubleKey.InsulinTrafficJamCgmLag.key)
                           ) recomputeActivityHistory()
                       }, { aapsLogger.error(LTag.APS, "Activity curve settings", it) })
        // A workout marked by hand was changed or removed afterwards: the curve is worked out again from there
        activitySettingsDisposable += rxBus
            .toObservable(EventActivityWorkoutsChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ reworkActivityFrom(it.from) }, { aapsLogger.error(LTag.APS, "Activity workouts", it) })
        var count = 0
        val apsResults = persistenceLayer.getApsResults(dateUtil.now() - T.days(1).msecs(), dateUtil.now())
        apsResults.forEach {
            val glucose = it.glucoseStatus?.glucose ?: return@forEach
            val variableSens = it.variableSens ?: return@forEach
            val timestamp = it.date
            val key = timestamp - timestamp % T.mins(minutesClass).msecs() + glucose.toLong()
            if (variableSens > 0) autoIsfCache.put(key, variableSens)
            count++
        }
        aapsLogger.debug(LTag.APS, "Loaded $count variable sensitivity values from database")
    }

    override fun onStop() {
        watchStepsDisposable.clear()
        activitySettingsDisposable.clear()
        super.onStop()
    }

    // irrelevant here but gets called by other profile functions and must be TRUE; otherwise averageISF falls back to profile sens
    override fun supportsDynamicIsf() = true    //false //: Boolean = preferences.get(BooleanKey.ApsUseAutoIsf)

    /** Sick days ([SickDays]): the basal rate times the running one's factor, the ISF and the carb ratio divided by it. */
    override fun supportsSickDays() = true

    /** The carb ratio is the profile's, divided by the factor of a sick day running then ([getIc]). */
    override fun supportsDynamicIc() = true

    override fun getIc(profile: Profile): Double? = getIc(dateUtil.now(), profile)

    /**
     * The carb ratio at [timestamp] while a sick day runs then: the profile's, divided by the sick day's factor, as a
     * profile switch percentage divides it. Null otherwise: the profile's own. The bolus wizard, the carbs on board and
     * the loop all take it from the profile, which asks for it here.
     */
    override fun getIc(timestamp: Long, profile: Profile): Double? {
        val factor = sickDayFactorAt(timestamp)
        return if (factor == 1.0) null else profile.getIcTimeFromMidnight(MidnightUtils.secondsFromMidnight(timestamp)) / factor
    }

    /** The sick days as the profile page's sick-day switch keeps them, read once per change. */
    private var sickDaysRead: Pair<String, SickDays> = "" to SickDays.NONE

    /** The factor on the insulin need at [time]: that of the sick day running then, 1 if none ([SickDays]). */
    internal fun sickDayFactorAt(time: Long): Double = sickDays().factorAt(time)

    private fun sickDays(): SickDays {
        val stored: String? = preferences.get(StringNonKey.SickDays)
        val read = sickDaysRead
        if (stored == read.first) return read.second
        return SickDays.decode(stored).also { sickDaysRead = (stored ?: "") to it }
    }

    /** The sick day the home screen's notification was last set for, to set it again only when it changes. */
    private var sickDayNotified: SickDays.SickDay? = null

    /**
     * Shows the running sick day on the home screen, with when its sick period started ([since]), as long as it runs,
     * and takes the notice away once none runs. It is set again only when the sick day changes, and after a restart.
     */
    internal fun notifySickDay(sickDay: SickDays.SickDay?, since: Long) {
        if (sickDay == sickDayNotified) return
        sickDayNotified = sickDay
        if (sickDay == null) uiInteraction.dismissNotification(Notification.SICK_DAY)
        else uiInteraction.addNotification(
            Notification.SICK_DAY, rh.gs(app.aaps.core.ui.R.string.sick_day_since, sickDay.percentage, dateUtil.dateAndTimeString(since)), Notification.INFO
        )
    }

    override fun getIsfMgdl(profile: Profile, caller: String): Double? {
        val start = dateUtil.now()
        val multiplier = (profile as ProfileSealed.EPS).value.originalPercentage / 100.0
        val sensitivity = calculateVariableIsf(start)
        if (sensitivity.second == null && caller == "OpenAPSSMBPlugin")
            uiInteraction.addNotificationValidTo(
                Notification.DYN_ISF_FALLBACK, start,
                rh.gs(R.string.fallback_to_isf_no_tdd, sensitivity.first), Notification.INFO, dateUtil.now() + T.mins(1).msecs()
            )
        else
            uiInteraction.dismissNotification(Notification.DYN_ISF_FALLBACK)
        profiler.log(LTag.APS, String.format(Locale.getDefault(), "getIsfMgdl() %s %f %s %s", sensitivity.first, sensitivity.second, dateUtil.dateAndTimeAndSecondsString(start), caller), start)
        // while a sick day runs, the profile's ISF divided by its factor, as a profile switch percentage divides it
        return sensitivity.second?.let { it * multiplier } ?: sickDayFactorAt(start).takeIf { it != 1.0 }?.let { profile.getProfileIsfMgdl() / it }
    }

    override fun getAverageIsfMgdl(timestamp: Long, caller: String): Double? {
        var count = 0
        var sum = 0.0
        val start = timestamp - T.hours(24).msecs()
        autoIsfCache.forEach { key, value ->
            if (key in start..timestamp) {
                count++
                sum += value
            }
        }
        val sensitivity = if (count == 0) null else sum / count
        aapsLogger.debug(LTag.APS, "getAverageIsfMgdl() $sensitivity from $count values ${dateUtil.dateAndTimeAndSecondsString(timestamp)} $caller")
        return sensitivity
    }

    override fun getSensitivityOverviewString(): String? = null // placeholder for Auto ISF Detailed information for overview

    override fun specialEnableCondition(): Boolean {
        return config.isEngineeringMode() && config.isDev() &&
            try {
                activePlugin.activePump.pumpDescription.isTempBasalCapable
            } catch (_: Exception) {
                // may fail during initialization
                true
            }
    }

    override fun specialShowInListCondition(): Boolean {
        try {
            val pump = activePlugin.activePump
            return pump.pumpDescription.isTempBasalCapable
        } catch (_: Exception) {
            return true
        }
    }

    override fun preprocessPreferences(preferenceFragment: PreferenceFragmentCompat) {
        super.preprocessPreferences(preferenceFragment)
        val smbAlwaysEnabled = preferences.get(BooleanKey.ApsUseSmbAlways)
        val advancedFiltering = activePlugin.activeBgSource.advancedFilteringSupported()
        preferenceFragment.findPreference<SwitchPreference>(BooleanKey.ApsUseSmbWithCob.key)?.isVisible = !smbAlwaysEnabled || !advancedFiltering
        preferenceFragment.findPreference<SwitchPreference>(BooleanKey.ApsUseSmbWithLowTt.key)?.isVisible = !smbAlwaysEnabled || !advancedFiltering
        preferenceFragment.findPreference<SwitchPreference>(BooleanKey.ApsUseSmbAfterCarbs.key)?.isVisible = !smbAlwaysEnabled || !advancedFiltering
    }

    private val autoIsfCache = LongSparseArray<Double>()

    @Synchronized
    private fun calculateVariableIsf(timestamp: Long): Pair<String, Double?> {
        val profile = profileFunction.getPlainProfile(timestamp)
        if (profile == null) return Pair("OFF", null)
        val glucose = glucoseStatusProvider.glucoseStatusData?.glucose ?: return Pair("GLUC", null)
        // Round down to minutesClass min and use it as a key for caching
        // Add BG to key as it affects calculation
        val key = timestamp - timestamp % T.mins(minutesClass).msecs() + glucose.toLong()
        val sensitivity = autoISF(profile)
        if (sensitivity > 0) {
            // can default to 0, e.g. for the first 2-3 loops in a virgin setup
            aapsLogger.debug("calculateVariableIsf CALC ${dateUtil.dateAndTimeAndSecondsString(timestamp)} $sensitivity")
            autoIsfCache.put(key, sensitivity)
            if (autoIsfCache.size() > 1000) autoIsfCache.clear()
        }
        // this return is mandatory, otherwise it messed up the AutoISF algo.
        return Pair("OFF", null)
    }

    override fun invoke(initiator: String, tempBasalFallback: Boolean) {
        aapsLogger.debug(LTag.APS, "invoke from $initiator tempBasalFallback: $tempBasalFallback")
        lastAPSResult = null
        val glucoseStatus = glucoseStatusProvider.glucoseStatusData
        val profile = profileFunction.getProfile()
        val pump = activePlugin.activePump
        if (profile == null) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(app.aaps.core.ui.R.string.no_profile_set)))
            aapsLogger.debug(LTag.APS, rh.gs(app.aaps.core.ui.R.string.no_profile_set))
            return
        }
        if (!isEnabled()) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(R.string.openapsma_disabled)))
            aapsLogger.debug(LTag.APS, rh.gs(R.string.openapsma_disabled))
            return
        }
        if (glucoseStatus == null) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(R.string.openapsma_no_glucose_data)))
            aapsLogger.debug(LTag.APS, rh.gs(R.string.openapsma_no_glucose_data))
            return
        }

        val inputConstraints = ConstraintObject(0.0, aapsLogger) // fake. only for collecting all results

        if (!hardLimits.checkHardLimits(profile.dia, app.aaps.core.ui.R.string.profile_dia, hardLimits.minDia(), hardLimits.maxDia())) return
        if (!hardLimits.checkHardLimits(
                profile.getIcTimeFromMidnight(MidnightUtils.secondsFromMidnight()),
                app.aaps.core.ui.R.string.profile_carbs_ratio_value,
                hardLimits.minIC(),
                hardLimits.maxIC()
            )
        ) return
        if (!hardLimits.checkHardLimits(profile.getIsfMgdl("OpenAPSAutoISFPlugin"), app.aaps.core.ui.R.string.profile_sensitivity_value, HardLimits.MIN_ISF, HardLimits.MAX_ISF)) return
        if (!hardLimits.checkHardLimits(profile.getMaxDailyBasal(), app.aaps.core.ui.R.string.profile_max_daily_basal_value, 0.02, hardLimits.maxBasal())) return
        if (!hardLimits.checkHardLimits(pump.baseBasalRate, app.aaps.core.ui.R.string.current_basal_value, 0.01, hardLimits.maxBasal())) return

        // End of check, start gathering data

        val autoIsfMode = true  //supportsDynamicIsf()  // preferences.get(BooleanKey.ApsUseAutoIsf)
        val smbEnabled = preferences.get(BooleanKey.ApsUseSmb)
        val advancedFiltering = constraintsChecker.isAdvancedFilteringEnabled().also { inputConstraints.copyReasons(it) }.value()

        val now = dateUtil.now()
        val tb = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)
        val currentTemp = CurrentTemp(
            duration = tb?.plannedRemainingMinutes ?: 0,
            rate = tb?.convertedToAbsolute(now, profile) ?: 0.0,
            minutesrunning = tb?.getPassedDurationToTimeInMinutes(now)
        )
        var minBg = hardLimits.verifyHardLimits(Round.roundTo(profile.getTargetLowMgdl(), 0.1), app.aaps.core.ui.R.string.profile_low_target, HardLimits.LIMIT_MIN_BG[0], HardLimits.LIMIT_MIN_BG[1])
        var maxBg = hardLimits.verifyHardLimits(Round.roundTo(profile.getTargetHighMgdl(), 0.1), app.aaps.core.ui.R.string.profile_high_target, HardLimits.LIMIT_MAX_BG[0], HardLimits.LIMIT_MAX_BG[1])
        var targetBg = hardLimits.verifyHardLimits(profile.getTargetMgdl(), app.aaps.core.ui.R.string.temp_target_value, HardLimits.LIMIT_TARGET_BG[0], HardLimits.LIMIT_TARGET_BG[1])
        var isTempTarget = false
        persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())?.let { tempTarget ->
            isTempTarget = true
            minBg = hardLimits.verifyHardLimits(tempTarget.lowTarget, app.aaps.core.ui.R.string.temp_target_low_target, HardLimits.LIMIT_TEMP_MIN_BG[0], HardLimits.LIMIT_TEMP_MIN_BG[1])
            maxBg = hardLimits.verifyHardLimits(tempTarget.highTarget, app.aaps.core.ui.R.string.temp_target_high_target, HardLimits.LIMIT_TEMP_MAX_BG[0], HardLimits.LIMIT_TEMP_MAX_BG[1])
            targetBg = hardLimits.verifyHardLimits(tempTarget.target(), app.aaps.core.ui.R.string.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG[0], HardLimits.LIMIT_TEMP_TARGET_BG[1])
        }
        // for key AutoISF results assign defaults
        autoIsfValues = AIV(
            timestamp = now,
            acceIsf = 1.0,
            bgIsf =  1.0,
            ppIsf = 1.0,
            driftIsf = 1.0,
            duraIsf = 1.0,
            finalIsf = 1.0,
            iobThEffective = 0.0
        )

        var autosensResult = AutosensResult()
        // A sick day running: the basal rate times its factor, the ISF (sens, through getIsfMgdl, and autoISF's) and the
        // carb ratio (through getIc) divided by it, and iobTH times it, as with a profile switch percentage, on top of any
        val sickDay = sickDays().runningAt(now)
        val sickFactor = sickDay?.factor ?: 1.0
        val sickSince = sickDays().periodStartAt(now) ?: now
        notifySickDay(sickDay, sickSince)
        var variableSensitivity = profile.getProfileIsfMgdl() / sickFactor
        val sens = profile.getIsfMgdl("OpenAPSAutoISFPlugin")

        if (constraintsChecker.isAutosensModeEnabled().value()) {
            val autosensData = iobCobCalculator.getLastAutosensDataWithWaitForCalculationFinish("OpenAPSAutoISFPlugin")
            if (autosensData == null) {
                rxBus.send(EventResetOpenAPSGui(rh.gs(R.string.openaps_no_as_data)))
                return
            }
            autosensResult = autosensData.autosensResult
        } else autosensResult.sensResult = "autosens disabled"
        val iobArray = iobCobCalculator.calculateIobArrayForSMB(autosensResult, preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens), preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget), isTempTarget)
        val mealData = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
        val iobData = iobArray[0]
        val profile_percentage = if (profile is ProfileSealed.EPS) profile.value.originalPercentage else 100
        val microBolusAllowed = constraintsChecker.isSMBModeEnabled(ConstraintObject(tempBasalFallback.not(), aapsLogger)).also { inputConstraints.copyReasons(it) }.value()

        aapsLogger.debug(LTag.APS, "invoke found step counts 5m:$recentSteps5Minutes, 10m:$recentSteps10Minutes, 15m:$recentSteps15Minutes, 30m:$recentSteps30Minutes, 60m:$recentSteps60Minutes")
        consoleError.clear()
        consoleLog.clear()
        val calendar = Calendar.getInstance()
        val hour = max(1, calendar.get(Calendar.HOUR_OF_DAY))
        val activityRatio = activityMonitor(isTempTarget, glucoseStatus.glucose, targetBg, hour)
        val activityIsfRatio = preferences.get(DoubleKey.ActivityMonitorIsfRatio)
        val activityLog = if (consoleLog.size==0) "Activity Monitor skipped" else consoleLog[0]
        consoleLog.clear()
        if (sickDay != null)
            consoleError.add("Sick day ${sickDay.percentage}% since ${dateUtil.dateAndTimeString(sickSince)}: basal x$sickFactor, ISF and CR / $sickFactor, iobTH x$sickFactor")
        var stepActivityDetected = false
        var stepInactivityDetected = false
        // activity while either ratio is below 1: with the floor set to 1 the basal ratio stays at 1, the ISF ratio not
        if (activityRatio < 1 || activityIsfRatio < 1) { stepActivityDetected = true
        } else if (activityRatio>1)   { stepInactivityDetected = true}
        preferences.put(BooleanKey.ActivityMonitorStepsActive, stepActivityDetected)
        preferences.put(BooleanKey.ActivityMonitorStepsInactive, stepInactivityDetected)
        if (autoIsfMode) {
            variableSensitivity = autoISF(profile)
        }
        val lastAppStart = preferences.get(LongKey.AppStart)
        val elapsedTimeSinceLastStart = (dateUtil.now() - lastAppStart).milliseconds.inWholeMinutes
        val oapsProfile = OapsProfileAutoIsf(
            dia = 0.0, // not used
            min_5m_carbimpact = 0.0, // not used
            max_iob = constraintsChecker.getMaxIOBAllowed().also { inputConstraints.copyReasons(it) }.value(),
            max_daily_basal = profile.getMaxDailyBasal() * sickFactor,
            max_basal = constraintsChecker.getMaxBasalAllowed(profile).also { inputConstraints.copyReasons(it) }.value(),
            min_bg = minBg,
            max_bg = maxBg,
            target_bg = targetBg,
            carb_ratio = profile.getIc(),
            sens = sens,
            autosens_adjust_targets = false, // not used
            max_daily_safety_multiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier),
            current_basal_safety_multiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier),
            lgsThreshold = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsLgsThreshold)).toInt(),
            high_temptarget_raises_sensitivity = exerciseMode || highTemptargetRaisesSensitivity, //was false,
            low_temptarget_lowers_sensitivity = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens), // was false,
            sensitivity_raises_target = preferences.get(BooleanKey.ApsSensitivityRaisesTarget),
            resistance_lowers_target = preferences.get(BooleanKey.ApsResistanceLowersTarget),
            adv_target_adjustments = SMBDefaults.adv_target_adjustments,
            exercise_mode = SMBDefaults.exercise_mode,
            half_basal_exercise_target = preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget),
            // mod activity mode
            activity_detection = preferences.get(BooleanKey.ApsActivityDetection),
            recent_steps_5_minutes  = recentSteps5Minutes,
            recent_steps_10_minutes = recentSteps10Minutes,
            recent_steps_15_minutes = recentSteps15Minutes,
            recent_steps_30_minutes = recentSteps30Minutes,
            recent_steps_60_minutes = recentSteps60Minutes,
            phone_moved = phone_moved,
            time_since_start = elapsedTimeSinceLastStart,
            now = calendar.get(Calendar.HOUR_OF_DAY),
            // end mod
            maxCOB = SMBDefaults.maxCOB,
            // while a sick day runs, the basal rate above is not the pump's own: a neutral temp is set at it rather than
            // the temp cancelled, which would leave the pump at its own rate
            skip_neutral_temps = pump.setNeutralTempAtFullHour() && sickFactor == 1.0,
            remainingCarbsCap = SMBDefaults.remainingCarbsCap,
            enableUAM = constraintsChecker.isUAMEnabled().also { inputConstraints.copyReasons(it) }.value(),
            A52_risk_enable = SMBDefaults.A52_risk_enable,
            SMBInterval = preferences.get(IntKey.ApsMaxSmbFrequency),
            enableSMB_with_COB = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithCob),
            enableSMB_with_temptarget = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithLowTt),
            allowSMB_with_high_temptarget = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithHighTt),
            enableSMB_always = smbEnabled && preferences.get(BooleanKey.ApsUseSmbAlways) && advancedFiltering,
            enableSMB_after_carbs = smbEnabled && preferences.get(BooleanKey.ApsUseSmbAfterCarbs) && advancedFiltering,
            maxSMBBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb),
            maxUAMSMBBasalMinutes = preferences.get(IntKey.ApsUamMaxMinutesOfBasalToLimitSmb),
            bolus_increment = pump.pumpDescription.bolusStep,
            carbsReqThreshold = preferences.get(IntKey.ApsCarbsRequestThreshold),
            current_basal = activePlugin.activePump.baseBasalRate * sickFactor,
            temptargetSet = isTempTarget,
            autosens_max = preferences.get(DoubleKey.AutosensMax),
            out_units = if (profileFunction.getUnits() == GlucoseUnit.MMOL) "mmol/L" else "mg/dl",
            variable_sens = variableSensitivity,
            autoISF_version = autoIsfVersion,
            enable_autoISF = autoIsfWeights,
            autoISF_max = autoISF_max,
            autoISF_min = autoISF_min,
            bgAccel_ISF_weight = bgAccel_ISF_weight,
            bgBrake_ISF_weight = bgBrake_ISF_weight,
            pp_ISF_weight = pp_ISF_weight,
            lower_ISFrange_weight = lower_ISFrange_weight,
            higher_ISFrange_weight = higher_ISFrange_weight,
            dura_ISF_weight = dura_ISF_weight,
            smb_delivery_ratio = smb_delivery_ratio,
            smb_delivery_ratio_min = smb_delivery_ratio_min,
            smb_delivery_ratio_max = smb_delivery_ratio_max,
            smb_delivery_ratio_bg_range = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange),   //smb_delivery_ratio_bg_range was always in mg/dL
            smb_max_range_extension = smbMaxRangeExtension,
            enableSMB_EvenOn_OddOff_always = enableSMB_EvenOn_OddOff_always,
            iob_threshold_percent = iobThresholdPercent,
            profile_percentage = profile_percentage
        )
        var sensitivityRatio = 1.0
        // TODO eliminate
        val target_bg = (minBg + maxBg) / 2
        val exerciseModeActive = highTemptargetRaisesSensitivity && isTempTarget && target_bg > normalTarget
        val resistanceModeActive = oapsProfile.low_temptarget_lowers_sensitivity && isTempTarget && target_bg < normalTarget
        if ( exerciseModeActive || resistanceModeActive || stepActivityDetected || stepInactivityDetected ) {
            if (exerciseModeActive || resistanceModeActive) {
                // w/ target 100, temp target 110 = .89, 120 = 0.8, 140 = 0.67, 160 = .57, and 200 = .44
                // e.g.: Sensitivity ratio set to 0.8 based on temp target of 120; Adjusting basal from 1.65 to 1.35; ISF from 58.9 to 73.6
                //sensitivityRatio = 2/(2+(target_bg-normalTarget)/40);
                val resistanceMax = min(1.5, preferences.get(DoubleKey.AutosensMax))  // additional safety limit
                val c = (mgdlHalfBasalExerciseTarget - normalTarget)
                if (c * (c + target_bg - normalTarget) <= 0.0) {
                    sensitivityRatio = resistanceMax
                } else {
                    sensitivityRatio = c / (c + target_bg - normalTarget)
                    // limit sensitivityRatio to profile.autosens_max (1.2x by default)
                    sensitivityRatio = min(sensitivityRatio, resistanceMax)
                    sensitivityRatio = round(sensitivityRatio, 2)
                    //exerciseRatio = sensitivityRatio
                }
            } else {
                sensitivityRatio = activityRatio
            }
        }
        var iobTH_reduction_ratio = 1.0
        var use_iobTH = false
        if (iobThresholdPercent != 100) {
            val monitorApplies = !exerciseModeActive && !resistanceModeActive && (stepActivityDetected || stepInactivityDetected)
            iobTH_reduction_ratio = profile_percentage / 100.0 * sickFactor * iobThRatio(sensitivityRatio, monitorApplies)
            use_iobTH = true
        }
        // the effective iobTH, U: the SMB block (loop_smb) and the SMB cap (determine_basal) both use this one figure
        val iobThEffective = iobThresholdPercent / 100.0 * oapsProfile.max_iob * iobTH_reduction_ratio
        // The activity curve's effort part counted as insulin activity (EffortAccounting): what the working muscle takes up
        // now in the BGI, and what is still to come if the activity stopped now in the predictions and the insulin on
        // board, turned into insulin with the ISF determine_basal turns it back into glucose with, variable_sens. Not while
        // a low temp target sets the ratio instead; a high one switches the monitor off.
        val effortForecast = lastEffortForecast.takeIf { !exerciseModeActive && !resistanceModeActive }
        val loopIobArray = effortForecast?.let { EffortAccounting.withEffort(iobArray, it, variableSensitivity) } ?: iobArray
        val effortToCome = effortForecast?.let { EffortAccounting.toCome(it) } ?: 0.0
        if (effortForecast != null && effortToCome >= 0.05)
            consoleError.add(
                "Effort counted as insulin: uptake ${round(effortForecast[0], 1)} mg/dL/h, ${round(effortToCome, 1)} mg/dL to come " +
                    "if the activity stopped now, ${round(loopIobArray[0].iob - iobData.iob, 2)} U at ISF ${round(variableSensitivity, 1)}"
            )
        val loopWantedSmb = loop_smb(microBolusAllowed, oapsProfile, loopIobArray[0].iob, use_iobTH, iobThEffective)
        val flatBGsDetected = bgQualityCheck.state == BgQualityCheck.State.FLAT
        val smbRatio = determine_varSMBratio(glucoseStatus.glucose.toInt(), target_bg, loopWantedSmb)

        val gson = Gson()
        aapsLogger.debug(LTag.APS, ">>> Invoking determine_basal AutoISF <<<")
        aapsLogger.debug(LTag.APS, "Glucose status:     $glucoseStatus")
        aapsLogger.debug(LTag.APS, "Current temp:       $currentTemp")
        aapsLogger.debug(LTag.APS, "IOB data:           ${gson.toJson(iobArray)}")
        aapsLogger.debug(LTag.APS, "Profile:            $oapsProfile")
        aapsLogger.debug(LTag.APS, "Autosens data:      $autosensResult")
        aapsLogger.debug(LTag.APS, "Meal data:          $mealData")
        aapsLogger.debug(LTag.APS, "MicroBolusAllowed:  $microBolusAllowed")
        aapsLogger.debug(LTag.APS, "flatBGsDetected:    $flatBGsDetected")
        aapsLogger.debug(LTag.APS, "AutoIsfMode:        $autoIsfMode")
        //aapsLogger.debug(LTag.APS, "AutoISF extras:     ${Json.encodeToString(OapsProfile.serializer(), oapsProfile)}")

        determineBasalAutoISF.determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = currentTemp,
            iob_data_array = loopIobArray,
            profile = oapsProfile,
            autosens_data = autosensResult,
            meal_data = mealData,
            microBolusAllowed = microBolusAllowed,
            currentTime = now,
            flatBGsDetected = flatBGsDetected,
            autoIsfMode = autoIsfMode,
            loop_wanted_smb = loopWantedSmb,
            smb_ratio = smbRatio,
            smb_max_range_extension = smbMaxRangeExtension,
            iob_th_effective = if (use_iobTH) iobThEffective else null,
            activity_consoleLog = activityLog,
            auto_isf_consoleError = consoleError,
            auto_isf_consoleLog = consoleLog
        ).also {
            // the insulin on board shown and sent stays the insulin's own; the effort shows in the BGI and the log
            it.IOB = iobData.iob
            if (effortToCome >= 0.05) it.reason.append("; effort ${round(effortToCome, 0).toInt()} mg/dL to come")
            val determineBasalResult = apsResultProvider.get().with(it)
            // Preserve input data
            determineBasalResult.inputConstraints = inputConstraints
            determineBasalResult.autosensResult = autosensResult
            determineBasalResult.iobData = iobArray
            determineBasalResult.glucoseStatus = glucoseStatus
            determineBasalResult.currentTemp = currentTemp
            determineBasalResult.oapsProfileAutoIsf = oapsProfile
            determineBasalResult.mealData = mealData
            lastAPSResult = determineBasalResult
            lastAPSRun = now
            aapsLogger.debug(LTag.APS, "Result: $it")
            rxBus.send(EventAPSCalculationFinished())
        }
        // Record the multiplier the activity monitor put on the profile basal rate (ActivityMultiplierHistory), so that
        // the insulin engine keeps counting this time's basal against the profile basal the loop knew: the activity
        // ratio whenever determine_basal applied it, for activity or inactivity, unless a high or low temp target set
        // the ratio instead.
        val ttTarget = (oapsProfile.min_bg + oapsProfile.max_bg) / 2
        val tempTargetSetsRatio = oapsProfile.temptargetSet &&
            (((oapsProfile.exercise_mode || oapsProfile.high_temptarget_raises_sensitivity) && ttTarget > normalTarget) ||
                (oapsProfile.low_temptarget_lowers_sensitivity && ttTarget < normalTarget))
        val activityApplied = (stepActivityDetected || stepInactivityDetected) && !tempTargetSetsRatio
        val reworkedMeanwhile = synchronized(activityHistoryLock) {
            // and what the activity curve gave, so that both can be worked out again when its settings change
            lastCurveRun?.let { activityCurveRuns.record(it.copy(time = now, otherwise = if (tempTargetSetsRatio) null else it.otherwise)) }
            activityMultiplierHistory.record(now, if (activityApplied) activityRatio else 1.0)
            // and, for the Physical activity graph, the recovery ratio the basal rate, the ISF and iobTH took
            activityCurveHistory.record(now, if (activityApplied) activityIsfRatio else 1.0)
            // and the uptake the loop counted, which the deviations of the past 5-minute steps take off, with what the
            // muscle was taking up then beside it: the graph draws both, and the gap is the CGM lag's own content
            val counted = if (tempTargetSetsRatio) 0.0 else effortForecast?.get(0) ?: 0.0
            activityEffortHistory.record(now, counted, if (tempTargetSetsRatio) 0.0 else lastEffortInBlood)
            curveReworks != curveReworksAtMonitor
        }
        // a workout changed while this run was under way: its pools are from before the change, and are worked out again
        if (reworkedMeanwhile) reworkActivityFrom(now)
        autoIsfValues.timestamp = now
        //aapsLogger.debug(LTag.APS, "autoIsfValues to write contains: $autoIsfValues")
        disposable += persistenceLayer.insertOrUpdateAutoIsfValues(autoIsfValues).subscribe()
        //val autoIsfRecords = persistenceLayer.getAutoIsfValuesFromTime(now-100000L)
        //aapsLogger.debug(LTag.APS, "autoIsfValues records read contain: $autoIsfRecords")
        rxBus.send(EventOpenAPSUpdateGui())
    }

    override fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatus? = glucoseStatusCalculatorAutoIsf.getGlucoseStatusData(allowOldData)

    override fun isSuperBolusEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        value.set(false)
        return value
    }

    override fun applyMaxIOBConstraints(maxIob: Constraint<Double>): Constraint<Double> {
        if (isEnabled()) {
            val maxIobPref = preferences.get(DoubleKey.ApsSmbMaxIob)
            maxIob.setIfSmaller(maxIobPref, rh.gs(R.string.limiting_iob, maxIobPref, rh.gs(R.string.maxvalueinpreferences)), this)
            maxIob.setIfSmaller(hardLimits.maxIobSMB(), rh.gs(R.string.limiting_iob, hardLimits.maxIobSMB(), rh.gs(R.string.hardlimit)), this)
        }
        return maxIob
    }

    override fun applyBasalConstraints(absoluteRate: Constraint<Double>, profile: Profile): Constraint<Double> {
        if (isEnabled()) {
            var maxBasal = preferences.get(DoubleKey.ApsMaxBasal)
            if (maxBasal < profile.getMaxDailyBasal()) {
                maxBasal = profile.getMaxDailyBasal()
                absoluteRate.addReason(rh.gs(R.string.increasing_max_basal), this)
            }
            absoluteRate.setIfSmaller(maxBasal, rh.gs(app.aaps.core.ui.R.string.limitingbasalratio, maxBasal, rh.gs(R.string.maxvalueinpreferences)), this)

            // Check percentRate but absolute rate too, because we know real current basal in pump
            val maxBasalMultiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)
            val maxFromBasalMultiplier = floor(maxBasalMultiplier * profile.getBasal() * 100) / 100
            absoluteRate.setIfSmaller(
                maxFromBasalMultiplier,
                rh.gs(app.aaps.core.ui.R.string.limitingbasalratio, maxFromBasalMultiplier, rh.gs(R.string.max_basal_multiplier)),
                this
            )
            val maxBasalFromDaily = preferences.get(DoubleKey.ApsMaxDailyMultiplier)
            val maxFromDaily = floor(profile.getMaxDailyBasal() * maxBasalFromDaily * 100) / 100
            absoluteRate.setIfSmaller(maxFromDaily, rh.gs(app.aaps.core.ui.R.string.limitingbasalratio, maxFromDaily, rh.gs(R.string.max_daily_basal_multiplier)), this)
        }
        return absoluteRate
    }

    override fun isSMBModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        val enabled = preferences.get(BooleanKey.ApsUseSmb)
        if (!enabled) value.set(false, rh.gs(R.string.smb_disabled_in_preferences), this)
        return value
    }

    override fun isUAMEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        val enabled = preferences.get(BooleanKey.ApsUseUam)
        if (!enabled) value.set(false, rh.gs(R.string.uam_disabled_in_preferences), this)
        return value
    }

    override fun isAutosensModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        val enabled = preferences.get(BooleanKey.ApsUseAutosens)
        if (!enabled) value.set(false, rh.gs(R.string.autosens_disabled_in_preferences), this)
        return value
    }

    override fun configuration(): JSONObject =
        JSONObject()
            .put(BooleanKey.ApsUseDynamicSensitivity, preferences)
            .put(IntKey.ApsDynIsfAdjustmentFactor, preferences)

    override fun applyConfiguration(configuration: JSONObject) {
        configuration
            .store(BooleanKey.ApsUseDynamicSensitivity, preferences)
            .store(IntKey.ApsDynIsfAdjustmentFactor, preferences)
    }

    // Rounds value to 'digits' decimal places
    // different for negative numbers fun round(value: Double, digits: Int): Double = BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toDouble()
    fun round(value: Double, digits: Int): Double {
        if (value.isNaN()) return Double.NaN
        val scale = 10.0.pow(digits.toDouble())
        return (value * scale).roundToInt() / scale
    }

    fun convert_bg(value: Double): String =
        profileUtil.fromMgdlToStringInUnits(value).replace("-0.0", "0.0")

    fun convert_bg_to_units(value: Double, profile: OapsProfileAutoIsf): Double =
        if (profile.out_units == "mmol/L") value * Constants.MGDL_TO_MMOLL else value

    /**
     * The ratio iobTH takes: the one the ISF takes. While the activity monitor sets the ratio ([monitorApplies]) that is
     * its ratio for the ISF, for activity the activity curve's recovery part only: the effort part is glucose the muscle
     * takes up without insulin, which the loop counts as insulin activity (EffortAccounting), and it makes no unit of
     * insulin work better. Otherwise [sensitivityRatio], a temp target's.
     */
    internal fun iobThRatio(sensitivityRatio: Double, monitorApplies: Boolean): Double =
        if (monitorApplies) preferences.get(DoubleKey.ActivityMonitorIsfRatio) else sensitivityRatio

    fun activityMonitor(isTempTarget: Boolean, bg: Double, target_bg: Double, now: Int): Double
    {
        // Android starts the phone's step counter only for an app that has the Physical activity permission already:
        // should it have come after the app started, start it now.
        StepService.listen(context)
       if (preferences.get(BooleanKey.ActivityMonitorShowStepsFromSmartphone)) {
            val nowMillis = System.currentTimeMillis()
            val stepsCount = SC(
                duration = 0,
                timestamp = nowMillis,
                steps5min = recentSteps5Minutes,
                steps10min = recentSteps5Minutes + recentSteps10Minutes,
                steps15min = recentSteps5Minutes + recentSteps10Minutes + recentSteps15Minutes,
                steps30min = recentSteps30Minutes,
                steps60min = recentSteps60Minutes,
                steps180min = StepService.getRecentStepCount180Min(),
                device = "Smartphone"
            )
            disposable += persistenceLayer.insertOrUpdateStepsCount(stepsCount).subscribe()
        }

        // The activity curve's pools, brought up to the last completed minute of steps (ActivityCurve). They move on every
        // run, also while the monitor is off, a temp target holds or the phone lies still, so that they are current
        // whenever the curve applies. The steps are the phone's, or the watch's when the steps come from the watch.
        val fromWatch = !preferences.get(BooleanKey.ActivityMonitorShowStepsFromSmartphone)
        val currentMinute = StepService.currentMinute()
        // The watch sends its last completed minutes every 40 seconds: wait for them, for at most WATCH_WAIT_MINUTES.
        val horizon = if (!fromWatch) currentMinute
        else min(currentMinute, max(StepService.latestWatchMinute()?.plus(1) ?: Long.MIN_VALUE, currentMinute - StepService.WATCH_WAIT_MINUTES))
        // The steps are counted as they are taken, but the glucose they take up reaches the sensor a CGM lag later: the
        // curve carries the same stage the insulin model puts on its own activity, with the same setting, so that the
        // uptake the loop counts stands beside the deviations in time. A change of the setting re-converges within an
        // hour of runs; the two days already recorded keep the lag they were worked out with.
        val cgmLag = preferences.get(DoubleKey.InsulinTrafficJamCgmLag).coerceIn(0.0, 30.0)
        // Under the lock, so that a workout changed meanwhile ([reworkActivityFrom]) is worked out either before this or
        // after it, and never written over. The workouts marked by hand (automation "Start workout", changed afterwards
        // in Treatments) are read under it too: their minutes count at their intensity at least.
        val (minutes, workouts, advanced) = synchronized(activityHistoryLock) {
            val workouts = ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout))
            val stored = ActivityCurve.decode(preferences.get(StringNonKey.ActivityCurveState))
                ?: ((horizon - 1 - StepService.MINUTES_TO_KEEP) to ActivityCurve.State())
            val storedMinute = if (stored.first >= currentMinute) currentMinute - 1 else stored.first // should the clock go back, carry on from now
            val minutes = StepService.completedMinutesAfter(ActivityCurve.neededAfter(storedMinute), fromWatch)
            val advanced = ActivityCurve.advance(storedMinute, stored.second, horizon, minutes, cgmLag, curveWorkouts(workouts))
            preferences.put(StringNonKey.ActivityCurveState, ActivityCurve.encode(advanced.first, advanced.second))
            curveReworksAtMonitor = curveReworks
            Triple(minutes, workouts, advanced)
        }
        val (lastMinute, pools) = advanced
        val curveWorkouts = curveWorkouts(workouts)
        val running = workouts.runningAt(dateUtil.now())
        val settings = activitySettings()
        val activityEffortWeight = settings.fastWeight
        val activityRecoveryWeight = settings.lateWeight
        val curveRatio = ActivityCurve.ratio(pools, activityRecoveryWeight)
        val curveRecoveryPart = ActivityCurve.recoveryPart(pools, activityRecoveryWeight)
        // The effort part: the muscle's uptake now and its course ahead, which the loop counts as insulin activity
        // (EffortAccounting). The last minutes' steps still count in the 5-minute averages ahead, and the effort is taken
        // to carry on: for what is left of a workout marked by hand, which states its own end, else for the setting's
        // minutes (ActivityCurve.effortForecast).
        val pending = ActivityCurve.pendingIntensities(lastMinute, minutes, curveWorkouts)
        val carryOnSetting = preferences.get(IntKey.ActivityEffortCarryOn)
        val workoutLeft = running?.let { ((it.end - dateUtil.now()) / 60_000L).toInt() }
        val carryOn = (workoutLeft ?: carryOnSetting).coerceIn(0, ActivityCurve.CARRY_ON_MAX_MINUTES)
        val effortForecast = ActivityCurve.effortForecast(pools, pending, activityEffortWeight, cgmLag, carryOn)
        val effortUptake = effortForecast[0]                                        // what the CGM shows, which the loop counts
        val effortInBlood = ActivityCurve.effortUptake(pools, activityEffortWeight)  // what the muscle is taking up, for the log
        val effortToCome = EffortAccounting.toCome(effortForecast)
        val backfillLog = if (activityHistoryBackfilled) "" else {
            activityHistoryBackfilled = true
            backfillActivityHistory(dateUtil.now(), settings)
        }
        val lastFiveMinutes = StepService.completedMinutesAfter(horizon - 6, fromWatch).filter { it.first < horizon }.sumOf { it.second }
        val stepsLog = if (fromWatch) "watch $lastFiveMinutes steps in the last 5 min" else when (StepService.sensing) {
            StepService.Sensing.LISTENING     -> "phone $lastFiveMinutes steps in the last 5 min"
            StepService.Sensing.NO_PERMISSION -> "phone step counter off: AAPS lacks the Physical activity permission"
            StepService.Sensing.NO_SENSOR     -> "phone step counter off: the phone has none"
            StepService.Sensing.REFUSED       -> "phone step counter off: Android refused it"
            StepService.Sensing.NOT_STARTED   -> "phone step counter not started"
        }
        val workoutLog = running?.let { ", workout at intensity ${round(it.intensity, 1)} until ${dateUtil.timeString(it.end)}" } ?: ""
        // The share of the muscle's uptake the liver makes up for in a hard workout, while it lasts.
        val adrenalineLog = if (pools.adrenaline >= 0.005) ", liver makes up ${(pools.adrenaline * 100).roundToInt()}% of the uptake" else ""
        val curveLog = " (effort ${round(effortUptake, 1)} of ${round(effortInBlood, 1)} mg/dL/h shown, ${round(effortToCome, 1)} mg/dL to come over ${carryOn}+ min, recovery ${round(curveRecoveryPart, 2)}$adrenalineLog, $stepsLog$workoutLog$backfillLog)"

        val phoneMoved = PhoneMovementDetector.phoneMoved()
        val lastAppStart = preferences.get(LongKey.AppStart)
        //val elapsedTimeSinceLastStart = (dateUtil.now() - lastAppStart) / 60000
        val time_since_start = (dateUtil.now() - lastAppStart).milliseconds.inWholeMinutes
        val activityDetection = preferences.get(BooleanKey.ApsActivityDetection)
        val inactivity_scale_factor = preferences.get(DoubleKey.InactivityScaleFactor)          // profile.inactivity_scale_factor;
        val ignore_inactivity_overnight = preferences.get(BooleanKey.ActivityMonitorOvernight)  // profile.ignore_inactivity_overnight;
        val inactivity_idle_start =  preferences.get(IntKey.ActivityMonitorIdleStart)           // profile.inactivity_idle_start;
        val inactivity_idle_end = preferences.get(IntKey.ActivityMonitorIdleEnd)                // profile.inactivity_idle_end;

        val existSleepState = automationStateService.hasStateValues("Sleeping")
        val useSleepState = automationStateService.inState("Sleeping", "True")
        aapsLogger.debug(LTag.APS, "State json for Sleep mode: {\"Sleeping\":\"${automationStateService.getState("Sleeping")}\"}")
        // really still sleeping?
            if (useSleepState && (recentSteps5Minutes+recentSteps10Minutes+recentSteps15Minutes < recentSteps30Minutes) && now>=inactivity_idle_end) {
            automationStateService.setState("query_got_up", "query_it")
        }
        aapsLogger.debug(LTag.APS, "State json for got up query: {\"query_got_up\":\"${automationStateService.getState("query_got_up")}\"}")

        // What the monitor sets where the curve gives nothing: inactivity's ratio, or 1, and why
        val (otherwiseRatio, otherwiseLog) = when {
            // A phone lying still reads as inactivity: no inactivity detection then.
            !phoneMoved                                              ->
                1.0 to "Activity monitor disabled inactivity detection: Phone seems not to be carried for the last 15m"
            time_since_start < 60 && recentSteps60Minutes <= 200     ->
                1.0 to "Activity monitor initialising for ${60 - time_since_start} more minutes: inactivity detection disabled"
            useSleepState && recentSteps60Minutes <= 200             -> 1.0 to "Activity monitor disabled inactivity detection: sleeping state"
            ((inactivity_idle_start > inactivity_idle_end && (now >= inactivity_idle_start || now < inactivity_idle_end))  // includes midnight
                || (now >= inactivity_idle_start && now < inactivity_idle_end))                                           // excludes midnight
                && recentSteps60Minutes <= 200 && ignore_inactivity_overnight && !existSleepState ->
                1.0 to "Activity monitor disabled inactivity detection: sleeping hours"
            bg < target_bg && recentSteps60Minutes <= 200            -> 1.0 to "Activity monitor disabled inactivity detection: bg < target"
            recentSteps60Minutes < 50                                ->
                (1 + 0.2 * inactivity_scale_factor).let { it to "Activity monitor detected inactivity, basal ratio: $it, ISF ratio: $it" }
            recentSteps60Minutes <= 200                              ->
                (1 + 0.1 * inactivity_scale_factor).let { it to "Activity monitor detected partial inactivity, basal ratio: $it, ISF ratio: $it" }
            else                                                     -> 1.0 to "Activity monitor detected neutral state"
        }
        // Activity, now or in the hours before: the curve applies whether or not the phone has moved lately. The basal
        // rate, the ISF and iobTH take its recovery part (ActivityCurve); with the floor set to 1 the basal ratio stays at
        // 1 while the ISF ratio follows the recovery. The effort part is counted as insulin activity instead (invoke). A
        // high temp target switches the monitor off.
        val monitorOn = activityDetection && !(isTempTarget && target_bg > 99)
        val otherwise = if (monitorOn) otherwiseRatio else null
        // one ratio for the basal rate, the ISF and iobTH alike: with the effort counted as insulin activity, only the
        // recovery is left in it
        val activityRatio = ActivityCurve.applied(pools, otherwise, settings)
        val activityIsfRatio = activityRatio
        // the uptake to count, none where the monitor sets nothing
        lastEffortForecast = if (otherwise == null) null else effortForecast
        lastEffortInBlood = if (otherwise == null) 0.0 else effortInBlood
        // the forecast the graph draws ahead of now, from this run's own minute
        activityEffortHistory.forecast =
            lastEffortForecast?.let { ActivityEffortHistory.Forecast(dateUtil.now(), it, EffortAccounting.toCome(it)) }
        // for the loop run to record, so that its ratios and uptake can be worked out again when a weight or the floor changes
        lastCurveRun = ActivityCurveRuns.Run(dateUtil.now(), pools, otherwise, lastMinute)
        consoleLog.add(
            when {
                !activityDetection                       -> "Activity monitor disabled in settings$curveLog"
                !monitorOn                               -> "Activity monitor disabled: tempTarget above 99$curveLog"
                curveRatio < 1.0 || ActivityCurve.moving(pools) ->
                    "Activity monitor detected activity, recovery ratio: $activityRatio$curveLog"
                else                                     -> "$otherwiseLog$curveLog"
            }
        )
        preferences.put(DoubleKey.ActivityMonitorRatio, activityRatio)
        preferences.put(DoubleKey.ActivityMonitorIsfRatio, activityIsfRatio)
        var activityMsg = "Activity Monitor json: {\"activity_fast_weight\":$activityEffortWeight,\"activity_late_weight\":$activityRecoveryWeight"
        activityMsg += ",\"fast\":${pools.fast},\"carry\":${pools.carry},\"late\":${pools.late},\"adrenaline\":${pools.adrenaline},\"curve_ratio\":$curveRatio,\"activity_ratio\":$activityRatio"
        activityMsg += ",\"effort_uptake\":$effortUptake,\"effort_to_come\":$effortToCome,\"effort_counted\":${otherwise != null}"
        activityMsg += ",\"inactivity_scale_factor\":$inactivity_scale_factor"
        activityMsg += ",\"recentSteps5Minutes\":$recentSteps5Minutes,\"recentSteps10Minutes\":$recentSteps10Minutes,\"recentSteps15Minutes\":$recentSteps15Minutes"
        activityMsg += ",\"recentSteps30Minutes\":$recentSteps30Minutes,\"recentSteps60Minutes\":$recentSteps60Minutes"
        activityMsg += ",\"phone_moved\":$phoneMoved,\"time_since_start\":$time_since_start,\"activity_detection\":$activityDetection"
        activityMsg += ",\"ignore_inactivity_overnight\":$ignore_inactivity_overnight,\"inactivity_idle_start\":$inactivity_idle_start,\"inactivity_idle_end\":$inactivity_idle_end}"
        aapsLogger.debug(LTag.APS, activityMsg)
        return activityRatio
    }

    /** The activity curve's settings, held to their ranges. */
    internal fun activitySettings(): ActivityCurve.Settings = ActivityCurve.Settings(
        preferences.get(DoubleKey.ActivityFastWeight), preferences.get(DoubleKey.ActivityLateWeight)
    ).limited()

    /**
     * Works the last two days of activity ratios out again with the settings in force now, from what the activity curve
     * gave each loop run ([activityCurveRuns]): the basal ratios the insulin engine counts the delivered basal against
     * (ActivityMultiplierHistory), the ISF ratios of the Physical activity graph (ActivityCurveHistory) and the uptake the
     * deviations take off (ActivityEffortHistory), as the loop would have set them with these settings. The insulin on
     * board, the deviations, the graphs and all that is worked out from them are then calculated again from the first of
     * these runs on. Called when a weight, the floor or the CGM lag changes; what the loop decided then stays as it was.
     *
     * The CGM stage is worked out again too ([ActivityCurve.reseen]), from the recorded pools at the lag in force now, so
     * that the uptake reads as the sensor would have shown it with this lag rather than the one of the day it was recorded.
     */
    internal fun recomputeActivityHistory() {
        val settings = activitySettings()
        val cgmLag = preferences.get(DoubleKey.InsulinTrafficJamCgmLag).coerceIn(0.0, 30.0)
        val from = synchronized(activityHistoryLock) {
            val recorded = activityCurveRuns.runs()
            if (recorded.isEmpty()) return
            val reseen = ActivityCurve.reseen(recorded.map { it.time to it.pools }, cgmLag)
            val runs = recorded.mapIndexed { i, run -> run.copy(pools = reseen[i]) }
            val ratios = runs.map { it.time to ActivityCurve.applied(it.pools, it.otherwise, settings) }
            activityMultiplierHistory.replace(ratios)
            activityCurveHistory.replace(ratios.map { (time, ratio) -> ActivityCurveHistory.Entry(time, ratio) })
            activityEffortHistory.replace(
                runs.map {
                    ActivityEffortHistory.Entry(
                        it.time, ActivityCurve.appliedEffort(it.pools, it.otherwise, settings),
                        ActivityCurve.appliedInBlood(it.pools, it.otherwise, settings)
                    )
                }
            )
            runs.first().time
        }
        aapsLogger.debug(LTag.APS, "Activity ratios worked out again from ${dateUtil.dateAndTimeString(from)} with $settings")
        rxBus.send(EventNewHistoryData(from, false))
    }

    /**
     * Works the activity curve out again from [from] on, after a workout marked by hand was changed or removed there
     * (EventActivityWorkoutsChanged): from the last loop run recorded before then ([activityCurveRuns]), whose pools the
     * change leaves as they were, through every run after it and on to the minute the loop has brought the curve up to,
     * with the workouts as they are now and the steps as [stepMinutes] has them. The runs get their new pools, and the
     * histories worked out from them their new basal ratios, ISF ratios and uptake, as when a weight changes
     * ([recomputeActivityHistory]); the loop's next run takes the curve up from its new pools, and the insulin on board
     * and the deviations are worked out again from the first run that changed, unless none did. A change before the first
     * run recorded is worked out from that run on.
     *
     * The steps are read before the lock is taken, since they may come from the database, and those StepService holds once
     * more under it: a loop run that came in between has brought the curve up to minutes that were not completed at the
     * first read, and they must count with their steps, not as minutes without any.
     */
    internal fun reworkActivityFrom(from: Long) {
        val settings = activitySettings()
        val cgmLag = preferences.get(DoubleKey.InsulinTrafficJamCgmLag).coerceIn(0.0, 30.0)
        val fromWatch = !preferences.get(BooleanKey.ActivityMonitorShowStepsFromSmartphone)
        val recorded = activityCurveRuns.runs()
        if (recorded.isEmpty()) return
        val start = recorded[max(0, recorded.indexOfLast { it.time < from })]
        val first = ActivityCurve.neededAfter(start.minute) + 1
        val read = stepMinutes(first, fromWatch)
        val firstChanged = synchronized(activityHistoryLock) {
            curveReworks++
            // those StepService holds as they are now, which reach as far as any loop run has counted
            val minutes = (read + StepService.completedMinutesAfter(first - 1, fromWatch)).toMap().toList().sortedBy { it.first }
            val workouts = curveWorkouts(ActivityWorkouts.decode(preferences.get(StringNonKey.ActivityWorkout)))
            // the runs as they are now: a loop run may have recorded one since they were read
            val after = activityCurveRuns.runs().filter { it.time > start.time }
            var lastMinute = start.minute
            var pools = start.pools
            val reworked = after.map { run ->
                val advanced = ActivityCurve.advance(lastMinute, pools, run.minute + 1, minutes, cgmLag, workouts)
                lastMinute = advanced.first
                pools = advanced.second
                run.copy(pools = pools, minute = lastMinute)
            }
            // and on to the minute the loop has brought the curve up to, which its next run takes up from
            ActivityCurve.decode(preferences.get(StringNonKey.ActivityCurveState))?.let { (stateMinute, _) ->
                if (stateMinute > start.minute) {
                    val advanced = ActivityCurve.advance(lastMinute, pools, stateMinute + 1, minutes, cgmLag, workouts)
                    preferences.put(StringNonKey.ActivityCurveState, ActivityCurve.encode(advanced.first, advanced.second))
                }
            }
            // a change the runs do not feel (the part of a running workout still ahead) leaves the histories as they are
            if (reworked.isEmpty() || reworked == after) return@synchronized null
            activityCurveRuns.replace(reworked)
            val ratios = reworked.map { it.time to ActivityCurve.applied(it.pools, it.otherwise, settings) }
            activityMultiplierHistory.replace(ratios)
            activityCurveHistory.replace(ratios.map { (time, ratio) -> ActivityCurveHistory.Entry(time, ratio) })
            activityEffortHistory.replace(
                reworked.map {
                    ActivityEffortHistory.Entry(
                        it.time, ActivityCurve.appliedEffort(it.pools, it.otherwise, settings),
                        ActivityCurve.appliedInBlood(it.pools, it.otherwise, settings)
                    )
                }
            )
            reworked.first().time
        } ?: return
        aapsLogger.debug(LTag.APS, "Activity curve worked out again from ${dateUtil.dateAndTimeString(firstChanged)} for a changed workout")
        rxBus.send(EventNewHistoryData(firstChanged, false))
    }

    /** The workouts marked by hand as the activity curve counts them, in its minutes. */
    private fun curveWorkouts(workouts: ActivityWorkouts): List<ActivityCurve.Workout> =
        workouts.workouts.map { ActivityCurve.Workout(StepService.minuteAt(it.start) until StepService.minuteAt(it.end), it.intensity) }

    /**
     * The minutes with steps from [first] on, as (minute, steps), oldest first: those the loop counted, as long as
     * StepService still holds them (in memory, since the app started), and before that the step counts in the database,
     * spread over their minutes as for the two days before the loop's own records ([spreadOverMinutes]).
     */
    private fun stepMinutes(first: Long, fromWatch: Boolean): List<Pair<Long, Int>> {
        val held = StepService.completedMinutesAfter(first - 1, fromWatch)
        val heldFrom = StepService.firstMinute(fromWatch) ?: StepService.currentMinute()
        if (heldFrom <= first) return held
        val counted = spreadOverMinutes(persistenceLayer.getStepsCountFromTimeToTime((first - 10) * 60_000L, (heldFrom + 10) * 60_000L))
            .filter { it.first in first until heldFrom }
        return counted + held.filter { it.first >= heldFrom }
    }

    /**
     * The minutes with steps that the step counts in the database tell, as (minute, steps), oldest first. Each record holds
     * the count of the 5-minute block before the one it was taken in, spread evenly over its minutes. The blocks are
     * centred on the 5-minute marks, in StepService and in the watch app alike: block k covers the minutes 5k - 2 to 5k + 2.
     */
    private fun spreadOverMinutes(counts: List<SC>): List<Pair<Long, Int>> {
        val fiveMinutes = 5 * 60 * 1000L
        val blocks = HashMap<Long, Int>()
        for (stepsCount in counts) {
            val block = (stepsCount.timestamp / fiveMinutes.toDouble()).roundToLong() - 1
            blocks[block] = max(blocks[block] ?: 0, stepsCount.steps5min)
        }
        return blocks.entries.sortedBy { it.key }.flatMap { (block, steps) ->
            val perMinute = (steps / 5.0).roundToInt()
            (5 * block - 2..5 * block + 2).map { it to perMinute }
        }.filter { it.second > 0 }
    }

    /**
     * Fills in the two days before the first loop run that recorded them: the runs the activity ratios are worked out
     * again from ([activityCurveRuns]), the Physical activity graph's history of the ISF ratio (ActivityCurveHistory) and
     * the uptake the deviations take off (ActivityEffortHistory).
     * The pools come from the step counts in the database (the phone's or the watch's, whichever was the step source
     * then): each 5-minute count spread evenly over its minutes and run through the same curve, after a day of the counts
     * before it to fill the pools. Spread evenly, stop and go counts less than the loop's minute-by-minute steps make it,
     * and a workout marked by hand is not in them.
     *
     * The ISF ratio is the curve's own with [settings], from those pools ([ActivityCurve.applied]), so that a new install,
     * whose preferences hold none of the loop's records, still shows the two days the step counts cover. What the monitor
     * set beside the curve comes from the loop's record of the basal ratio (ActivityMultiplierHistory), as far as it
     * tells: where it applied inactivity's (above 1), that; where it applied activity's (below 1), 1, since what it would
     * have set beside the curve is not known; and otherwise 1, unless the monitor is switched off now, when the curve sets
     * nothing at all. A temp target in force then is no reason to leave a stretch out: the curve says what the basal need
     * was, and a target is not a need, so the basal withheld below that need over a high target counts as it does
     * anywhere. The uptake counts wherever no basal ratio was in force: below 1 the versions before this one cut the basal
     * rate for the effort instead, which the insulin engine still counts against, and above 1 the monitor saw no activity.
     *
     * The basal ratio is worked out again too (ActivityMultiplierHistory), for every slot the steps cover. The insulin
     * engine counts the basal delivered in a past minute against the profile rate times that multiplier, so without it the
     * basal the loop held back for activity reads as insulin that went missing, and the loop gives it back after the
     * exercise that saved it. The curve states what the basal need was, whatever was delivering then: basal above that
     * need was on board and acted, whether the loop knew it or not, so the reconstruction does not ask whether a loop ran.
     * The insulin on board and the deviations are then worked out again from the first slot filled. Once per app start;
     * what the loop recorded is never replaced. Returns what it did, for the loop's log.
     */
    internal fun backfillActivityHistory(now: Long, settings: ActivityCurve.Settings): String {
        val fiveMinutes = 5 * 60 * 1000L
        val cgmLag = preferences.get(DoubleKey.InsulinTrafficJamCgmLag).coerceIn(0.0, 30.0)
        val from = (now - ActivityCurveHistory.KEEP_MS) / fiveMinutes * fiveMinutes
        val isfRecorded = activityCurveHistory.entries(0, Long.MAX_VALUE)
        val isfUntil = isfRecorded.firstOrNull()?.time ?: now
        val runsUntil = activityCurveRuns.firstTime() ?: now
        val effortUntil = activityEffortHistory.firstTime() ?: now
        val until = maxOf(isfUntil, runsUntil, effortUntil)
        if (until - from < fiveMinutes) return ", two days already recorded"
        val warmUp = 24 * 60 * 60 * 1000L
        val counts = persistenceLayer.getStepsCountFromTimeToTime(from - warmUp, until)
        val minutes = spreadOverMinutes(counts)
        val monitorOn = preferences.get(BooleanKey.ApsActivityDetection)
        val runs = ArrayList<ActivityCurveRuns.Run>()
        val entries = ArrayList<ActivityCurveHistory.Entry>()
        val efforts = ArrayList<ActivityEffortHistory.Entry>()
        val multipliers = ArrayList<Pair<Long, Double>>()
        var lastMinute = (from - warmUp) / 60_000L - 1
        var pools = ActivityCurve.State()
        var recorded = 0 // the loop's ISF entry in force, once its record starts
        var time = from
        while (time < until) {
            val advanced = ActivityCurve.advance(lastMinute, pools, time / 60_000L + 1, minutes, cgmLag)
            lastMinute = advanced.first
            pools = advanced.second
            val basalRatio = activityMultiplierHistory.multiplierAt(time)
            // what the monitor set beside the curve, as far as the loop's record of the basal ratio tells
            val otherwise = when {
                basalRatio > 1.0 -> basalRatio   // inactivity's ratio
                basalRatio < 1.0 -> 1.0          // activity: what it would have set beside the curve is not known
                !monitorOn       -> null         // the monitor switched off: the curve sets nothing at all
                else             -> 1.0
            }
            val applied = ActivityCurve.applied(pools, otherwise, settings)
            val isfRatio = if (time < isfUntil)
                applied.also { entries.add(ActivityCurveHistory.Entry(time, it)) }
            else {
                while (recorded + 1 < isfRecorded.size && isfRecorded[recorded + 1].time <= time) recorded++
                isfRecorded[recorded].isfRatio
            }
            if (time < runsUntil) {
                runs.add(ActivityCurveRuns.Run(time, pools, otherwise, lastMinute))
                // the basal rate the body needed in that slot, for the insulin engine to count the delivered basal against
                multipliers.add(time to applied)
            }
            if (time < effortUntil)
                efforts.add(
                    ActivityEffortHistory.Entry(
                        time,
                        if (basalRatio == 1.0) ActivityCurve.appliedEffort(pools, otherwise, settings) else 0.0,
                        if (basalRatio == 1.0) ActivityCurve.appliedInBlood(pools, otherwise, settings) else 0.0
                    )
                )
            time += fiveMinutes
        }
        synchronized(activityHistoryLock) {
            if (runs.isNotEmpty()) activityCurveRuns.addEarlier(runs)
            if (entries.isNotEmpty()) activityCurveHistory.addEarlier(entries)
            if (efforts.isNotEmpty()) activityEffortHistory.addEarlier(efforts)
            if (multipliers.isNotEmpty()) activityMultiplierHistory.addEarlier(multipliers)
        }
        // the basal ratios and the uptake move the insulin on board and the deviations of those two days
        if (multipliers.any { it.second != 1.0 } || efforts.any { it.uptake > 0.0 }) rxBus.send(EventNewHistoryData(from, false))
        val latest = counts.maxOfOrNull { it.timestamp }
        aapsLogger.debug(
            LTag.APS,
            "Activity history worked out from ${dateUtil.dateAndTimeString(from)}: ${counts.size} step records in the database, " +
                "${minutes.size} minutes with steps, latest ${latest?.let { dateUtil.dateAndTimeString(it) } ?: "none"}; " +
                "${entries.size} ISF ratios, ${runs.size} runs, ${efforts.size} uptakes, " +
                "${multipliers.count { it.second != 1.0 }} of ${multipliers.size} loop runs with a basal ratio"
        )
        // the loop's log says it in one line: the step counts are the only thing a new install can work the two days out from
        return when {
            counts.isEmpty()  -> ", no step counts in the database for the two days"
            minutes.isEmpty() -> ", ${counts.size} step records in the database, none with steps"
            else              -> ", two days worked out from ${counts.size} step records"
        }
    }

    fun autoISF(profile: Profile): Double {
        // divided by the factor of a sick day running, as by a profile switch percentage
        val sens = profile.getProfileIsfMgdl() / sickDayFactorAt(dateUtil.now())
        val glucose_status = glucoseStatusProvider.glucoseStatusData as GlucoseStatusAutoIsf?

        val high_temptarget_raises_sensitivity = exerciseMode || highTemptargetRaisesSensitivity
        var target_bg = hardLimits.verifyHardLimits(profile.getTargetMgdl(), app.aaps.core.ui.R.string.temp_target_value, HardLimits.LIMIT_TARGET_BG[0], HardLimits.LIMIT_TARGET_BG[1])
        var isTempTarget = false
        persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())?.let { tempTarget ->
            isTempTarget = true
            target_bg = hardLimits.verifyHardLimits(tempTarget.target(), app.aaps.core.ui.R.string.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG[0], HardLimits.LIMIT_TEMP_TARGET_BG[1])
        }
        // the activity monitor's ratio for the ISF: the activity curve's recovery part only, or the inactivity ratio
        val activityIsfRatio = preferences.get(DoubleKey.ActivityMonitorIsfRatio)
        val stepActivityDetected = preferences.get(BooleanKey.ActivityMonitorStepsActive)
        val stepInactivityDetected = preferences.get(BooleanKey.ActivityMonitorStepsInactive)
        var sensitivityRatio = 1.0
        val exerciseModeActive = high_temptarget_raises_sensitivity && isTempTarget && target_bg > normalTarget
        val resistanceModeActive = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens)  && isTempTarget && target_bg < normalTarget
        if ( exerciseModeActive || resistanceModeActive || stepActivityDetected || stepInactivityDetected ) {
            if ( exerciseModeActive || resistanceModeActive ) {
                // w/ target 100, temp target 110 = .89, 120 = 0.8, 140 = 0.67, 160 = .57, and 200 = .44
                // e.g.: Sensitivity ratio set to 0.8 based on temp target of 120; Adjusting basal from 1.65 to 1.35; ISF from 58.9 to 73.6
                //sensitivityRatio = 2/(2+(target_bg-normalTarget)/40);
                val resistanceMax = min(1.5, preferences.get(DoubleKey.AutosensMax))  // additional safety limit
                val c = (mgdlHalfBasalExerciseTarget - normalTarget)
                if (c * (c + target_bg - normalTarget) <= 0.0) {
                    sensitivityRatio = resistanceMax
                    // consoleError.add("Sensitivity decrease for temp target of $target_bg limited by Autosens_max; ")

                } else {
                    sensitivityRatio = c / (c + target_bg - normalTarget)
                    // limit sensitivityRatio to profile.autosens_max (1.2x by default)
                }
                sensitivityRatio = min(sensitivityRatio, resistanceMax)
                sensitivityRatio = round(sensitivityRatio, 2)

            } else if ( stepActivityDetected ) {
                sensitivityRatio = activityIsfRatio
            } else if ( stepInactivityDetected ) {
                sensitivityRatio = activityIsfRatio
            }
        } else {
            var autosensResult = AutosensResult()

            if (constraintsChecker.isAutosensModeEnabled().value()) {
                iobCobCalculator.getLastAutosensDataWithWaitForCalculationFinish("OpenAPSAutoISFPlugin")?.also {
                    autosensResult = it.autosensResult
                }
            } else autosensResult.sensResult = "autosens disabled"
            sensitivityRatio = autosensResult.ratio
        }
        var skipWeights = false
        val calibrationMinutes = calibrationDuration - (dateUtil.now() - preferences.get(LongKey.FslCalibrationStart)) / 60000
        val calibrationStopsSMB = calibrationMinutes > 0 && !preferences.get(BooleanKey.FslCalibrationEnd)
        if (calibrationStopsSMB) {
            consoleError.add("AutoISF weights disabled while calibrating")
            skipWeights = true
        } else if ( !autoIsfWeights || glucose_status == null) {
            consoleError.add("AutoISF weights disabled in Preferences")
            skipWeights = true
        }
        if (skipWeights) {
            consoleError.add("----------------------------------")
            consoleError.add("end AutoISF")
            consoleError.add("----------------------------------")
            return round(sens / sensitivityRatio, 1)
        }
        val autosensResult = AutosensResult()

        if (constraintsChecker.isAutosensModeEnabled().value()) {
            val autosensData = iobCobCalculator.getLastAutosensDataWithWaitForCalculationFinish("OpenAPSAutoISFPlugin")
            if (autosensData == null) {
                rxBus.send(EventResetOpenAPSGui(rh.gs(R.string.openaps_no_as_data)))
                return sens
            }
            autosensData.autosensResult
        } else autosensResult.sensResult = "autosens disabled"

        val dura05: Double = glucose_status!!.duraISFminutes
        val avg05: Double = glucose_status.duraISFaverage
        val curve05: Double = glucose_status.duraISFcurveAverage
        val maxISFReduction: Double = autoISF_max
        var sens_modified = false
        var pp_ISF = 1.0
        var acce_ISF = 1.0
        var acce_weight = 1.0
        val bg_off = target_bg + 10.0 - glucose_status.glucose                      // move from central BG=100 to target+10 as virtual BG'=100


        // calculate acce_ISF from bg acceleration and adapt ISF accordingly
        val fit_corr: Double = glucose_status.corrSqu
        val bg_acce: Double = glucose_status.bgAcceleration
        //consoleError.add("Parabola fit results were acceleration:${round(bg_acce, 2)}, correlation:$fit_corr, duration:${glucose_status.parabolaMinutes}m")
        if (glucose_status.a2 != 0.0 && fit_corr >= 0.9) {
            var minmax_delta: Double = -glucose_status.a1 / 2 / glucose_status.a2 * 5      // back from 5min block to 1 min
            val minmax_value: Double = round(glucose_status.a0 - minmax_delta * minmax_delta / 25 * glucose_status.a2, 1)
            minmax_delta = round(minmax_delta, 1)
            if (minmax_delta > 0 && bg_acce < 0) {
                consoleError.add("Parabolic fit extrapolates a maximum of ${convert_bg(minmax_value)} in about $minmax_delta minutes")
            } else if (minmax_delta > 0 && bg_acce > 0.0) {

                consoleError.add("Parabolic fit extrapolates a minimum of ${convert_bg(minmax_value)} in about $minmax_delta minutes")
                if (minmax_delta <= 30 && minmax_value < target_bg) {   // start braking
                    acce_weight = -bgBrake_ISF_weight
                    consoleError.add("extrapolation below target soon: use bgBrake_ISF_weight instead")
                }
            }
        }
        if (fit_corr < 0.9) {
            consoleError.add("acce_ISF adaptation by-passed as correlation ${round(fit_corr, 3)} is too low")
            glucoseStatusCalculatorAutoIsf.lastFitProblem.takeIf { it.isNotEmpty() }?.let { consoleError.add("parabola fit scored no window - $it") }
        } else {
            val fit_share = 10 * (fit_corr - 0.9)                            // 0 at correlation 0.9, 1 at 1.00
            var cap_weight = 1.0                                             // full contribution above target
            if (acce_weight == 1.0 && glucose_status.glucose < target_bg) {  // below target acce goes towards target
                if (bg_acce > 0) {
                    if (bg_acce > 1) {
                        cap_weight = 0.5
                    }            // halve the effect below target
                    acce_weight = bgBrake_ISF_weight
                } else if (bg_acce < 0) {
                    acce_weight = bgAccel_ISF_weight
                }
            } else if (acce_weight == 1.0) {                                 // above target acce goes away from target
                if (bg_acce < 0.0) {
                    acce_weight = bgBrake_ISF_weight
                } else if (bg_acce > 0.0) {
                    acce_weight = bgAccel_ISF_weight
                }
            }
            acce_ISF = 1.0 + bg_acce * cap_weight * acce_weight * fit_share
            consoleError.add("acce_ISF adaptation is ${round(acce_ISF, 2)}")
            if (acce_ISF != 1.0) {
                sens_modified = true
            }
        }
        autoIsfValues.acceIsf = acce_ISF

        // kbountro: bgISF depends solely on glucose
        //val bg_ISF = 1 + interpolate(100 - bg_off)
        var bg_ISF = interpolate(glucose_status.glucose)
        bg_ISF = if (glucose_status.glucose > 90) {
            1 + bg_ISF * higher_ISFrange_weight
        } else {
            1 + bg_ISF * lower_ISFrange_weight
        }
        consoleError.add("bg_ISF adaptation is ${round(bg_ISF, 2)}")
        autoIsfValues.bgIsf = bg_ISF
        var liftISF: Double
        val final_ISF: Double
        if (bg_ISF < 1.0) {
            liftISF = min(bg_ISF, acce_ISF)
            if (acce_ISF > 1.0) {
                liftISF = bg_ISF * acce_ISF                                 // bg_ISF could become > 1 now
                consoleError.add("bg_ISF adaptation lifted to ${round(liftISF, 2)} as bg accelerates already")
            }
            final_ISF = withinISFlimits(liftISF, autoISF_min, maxISFReduction, sensitivityRatio, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)
            return min(720.0, round(sens / final_ISF, 1))         // observe ISF maximum of 720(?)
        } else if (bg_ISF > 1.0) {
            sens_modified = true
        }

        val bg_delta = glucose_status.delta
        val deltaType = "pp"
        when {
            bg_off > 0.0                     -> {
                consoleError.add("${deltaType}_ISF adaptation by-passed as average glucose < $target_bg+10")
            }

            glucose_status.shortAvgDelta < 0 -> {
                consoleError.add("${deltaType}_ISF adaptation by-passed as no rise or too short lived")
            }

            else                             -> {
                pp_ISF = 1.0 + max(0.0, bg_delta * pp_ISF_weight)
                consoleError.add("pp_ISF adaptation is ${round(pp_ISF, 2)}")
                if (pp_ISF != 1.0) {
                    sens_modified = true
                }

            }
        }
        autoIsfValues.ppIsf = pp_ISF

        var dura_ISF = 1.0
        val weightISF: Double = dura_ISF_weight
        // how long glucose has been above 150 mg/dL, at what average and since when, or that it is not above 150
        val duraState = DuraIsfWindow.describe(dura05, avg05, glucose_status.duraISFstart)
        when {
            // kbountro: New lower bound according to https://journals.sagepub.com/doi/pdf/10.1177/193229681000400416
            // (nothing counts when the newest reading's 5-minute average is not above it; the average of what counts must be too)
            //avg05 <= target_bg -> {
            glucose_status.duraISFstart == DuraIsfStart.NOT_ABOVE_FLOOR || avg05 <= DuraIsfWindow.FLOOR_MGDL -> {
                //consoleError.add("dura_ISF by-passed; avg. glucose $avg05 below target $target_bg")
                consoleError.add("dura_ISF by-passed: $duraState")
            }

            dura05 < 10.0      -> {
                consoleError.add("dura_ISF by-passed: $duraState; it needs 10 min")
            }

            // kbountro: New duraISF scaling according to https://journals.sagepub.com/doi/pdf/10.1177/193229681000400416
            else               -> {
                // fight the resistance at high levels: the curve's effect after an hour at a level, each minute adding its
                // share, built up over the hour and then held (DuraIsfWindow counts at most 60 minutes and averages the curve
                // over that time; min() keeps the hold whatever the source)
                val dura05Weight = min(dura05, DuraIsfWindow.MAX_MINUTES.toDouble()) / 60
                //val avg05Weight = weightISF / target_bg
                //dura_ISF += dura05Weight * avg05Weight * (avg05 - target_bg)
                val avg05Weight = weightISF
                dura_ISF += dura05Weight * avg05Weight * curve05
                sens_modified = true
                consoleError.add("dura_ISF: $duraState")
                consoleError.add("dura_ISF adaptation is ${round(dura_ISF, 2)}")
            }
        }
        autoIsfValues.duraIsf = dura_ISF

        // kbountro: dura_ISF is now multiplied universally with other weights
        if (sens_modified) {
            //liftISF = max(dura_ISF, max(bg_ISF, max(acce_ISF, pp_ISF)))
            liftISF = max(bg_ISF, max(acce_ISF, pp_ISF))
            consoleError.add("strongest autoISF factor is ${round(liftISF, 2)}")
            if (acce_ISF < 1.0) {
                consoleError.add("weakened to ${round(liftISF * acce_ISF, 2)} as bg decelerates already")
                liftISF = liftISF * acce_ISF
            }
            if (dura_ISF > 1.0) {
                consoleError.add("lifted to ${round(liftISF * dura_ISF, 2)} to fight resistance")
                liftISF = liftISF * dura_ISF
            }
            final_ISF = withinISFlimits(liftISF, autoISF_min, maxISFReduction, sensitivityRatio, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)
            return round(sens / final_ISF, 1)
        }
        consoleError.add("----------------------------------")
        consoleError.add("end AutoISF")
        consoleError.add("----------------------------------")
        return round(sens / sensitivityRatio, 1)     // nothing changed
    }

    // kbountro: Changed polygon according to https://journals.sagepub.com/doi/pdf/10.1177/193229681000400416 - now in
    // AutoIsfCurve, which dura_ISF's DuraIsfWindow uses too.
    fun interpolate(xdata: Double): Double = AutoIsfCurve.at(xdata)

    fun withinISFlimits(
        liftISF: Double, minISFReduction: Double, maxISFReduction: Double, sensitivityRatio: Double,
        exerciseModeActive: Boolean, resistanceModeActive: Boolean, stepActivityDetected:Boolean, stepInactivityDetected: Boolean
    ): Double {
        var liftISFlimited: Double = liftISF
        if (liftISF < minISFReduction) {
            consoleError.add("weakest autoISF factor ${round(liftISF, 2)} limited by autoISF_min $minISFReduction")
            liftISFlimited = minISFReduction
        } else if (liftISF > maxISFReduction) {
            consoleError.add("strongest autoISF factor ${round(liftISF, 2)} limited by autoISF_max $maxISFReduction")
            liftISFlimited = maxISFReduction
        }
        val finalISF: Double
        var originSens = ""
        when {
            exerciseModeActive          -> {
                finalISF = liftISFlimited * sensitivityRatio                //# on top of TT modification
                originSens = "including exercise mode impact"
            }
            resistanceModeActive        -> {
                finalISF = liftISFlimited * sensitivityRatio                //# on top of TT modification
                originSens = "including resistance mode impact"
            }
            stepActivityDetected        -> {
                finalISF = liftISFlimited * sensitivityRatio                //# on top of activity detection
                originSens  = "including activity detection impact"
            }
            stepInactivityDetected      -> {
                finalISF = liftISFlimited * sensitivityRatio                //# on top of inactivity detection
                originSens  = "including inactivity detection impact"
            }
            liftISFlimited >= 1         -> {                                // can we evr get here?
                finalISF = max(liftISFlimited, sensitivityRatio)
                if (liftISFlimited < sensitivityRatio) {
                    originSens = "from low TT modifier"
                }
            }
            else                        -> {
                finalISF = min(liftISFlimited, sensitivityRatio)            // low TT lowers sensitivity dominates
            }
        }
        consoleError.add("final ISF factor is ${round(finalISF, 2)} " + originSens)
        consoleError.add("----------------------------------")
        consoleError.add("end AutoISF")
        consoleError.add("----------------------------------")
        autoIsfValues.finalIsf = finalISF
        return finalISF
    }

    fun loop_smb(microBolusAllowed: Boolean, profile: OapsProfileAutoIsf, iob_data_iob: Double, useIobTh: Boolean, iobThEffective: Double): String {
        val iobThUser = preferences.get(IntKey.ApsAutoIsfIobThPercent)
        if (useIobTh) {
            val iobThPercent: Double
            if ( profile.max_iob<0.001 ) {
                iobThPercent = 0.0
                consoleLog.add("User setting iobTH disabled in LGS mode")
            } else {
                iobThPercent = round(iobThEffective/profile.max_iob*100.0, 0)
            }
            if (iobThPercent == iobThUser.toDouble()) {
                consoleLog.add("User setting iobTH=$iobThUser% not modulated")
            } else if (iobThPercent > 0.0) {
                consoleLog.add("User setting iobTH=$iobThUser% modulated to ${iobThPercent.toInt()}% or ${round(iobThEffective, 2)}U")
                consoleLog.add("  due to profile %, exercise mode or similar")
            }
        } else {
            consoleLog.add("User setting iobTH=100% disables iobTH method")
        }
        autoIsfValues.iobThEffective = if (useIobTh) iobThEffective else profile.max_iob
        // iobTH holds with or without SMB on even targets ([IobThreshold])
        fun iobThReached(): Boolean {
            if (!useIobTh || !IobThreshold.blocksSmb(iob_data_iob, iobThEffective)) return false
            consoleLog.add("SMB disabled: iob $iob_data_iob is at or above ${round(IobThreshold.RESUME_FRACTION * 100, 0).toInt()}% of effective iobTH ${round(iobThEffective, 2)}U")
            return true
        }

        if (!microBolusAllowed) {
            return "AAPS"                                                 // see message in enable_smb
        }

        if (preferences.get(BooleanKey.FslCalibrationTrigger)) {
            preferences.put(LongKey.FslCalibrationStart, dateUtil.now())
            preferences.put(BooleanKey.FslCalibrationTrigger, false)
            preferences.put(BooleanKey.FslCalibrationEnd, false)
        }
        val calibrationMinutes = calibrationDuration - (dateUtil.now() - preferences.get(LongKey.FslCalibrationStart)) / 60000
        val calibrationStopsSMB = calibrationMinutes > 0 && !preferences.get(BooleanKey.FslCalibrationEnd)
        var CalibrationMsg = "Calibration json: {\"calibrationStart\":${preferences.get(LongKey.FslCalibrationStart)},\"calibrationIgnore\":${preferences.get(BooleanKey.FslCalibrationEnd)}"
        CalibrationMsg += "}"
        aapsLogger.debug(LTag.APS, CalibrationMsg)
        if (calibrationStopsSMB) {
            consoleLog.add("SMB disabled while calibrating for another ${calibrationMinutes}m")
            return "blocked"
        } else if (enableSMB_EvenOn_OddOff_always) {
            //TODO: cleaner conversion back to original mmol/L if applicable
            var target = convert_bg_to_units(profile.target_bg, profile)
            // val msgType: String
            val evenTarget: Boolean
            val msgUnits: String
            val msgTail: String
            if (profile.out_units == "mmol/L") {
                evenTarget = round(target * 10.0, 0).toInt() % 2 == 0
                target = round(target, 1)
                msgUnits = "has"
                msgTail = "decimal"
            } else {
                evenTarget = round(target, 0).toInt() % 2 == 0
                target = round(target, 0)
                msgUnits = "is"
                msgTail = "number"
            }
            val msgEven: String = if (evenTarget) "even" else "odd"

            if (!evenTarget) {
                consoleLog.add("SMB disabled; current target $target $msgUnits $msgEven $msgTail")
                consoleLog.add("Loop allows minimal power")
                return "blocked"
            } else if (profile.max_iob == 0.0) {
                consoleLog.add("SMB disabled because of max_iob=0")
                return "blocked"
            } else if (iobThReached()) {
                consoleLog.add("Loop power level temporarily capped")
                return "iobTH"
            } else {
                consoleLog.add("SMB enabled; current target $target $msgUnits $msgEven $msgTail")
                return if (profile.target_bg < 100) {     // indirect assessment; later set it in GUI
                    consoleLog.add("Loop allows maximum power")
                    "fullLoop"                                      // even number
                } else {
                    consoleLog.add("Loop allows medium power")
                    "enforced"                                      // even number
                }
            }
        }
        if (iobThReached()) return "iobTH"
        consoleLog.add("Loop allows AAPS power level")
        return "AAPS"                                                      // leave it to standard AAPS
    }

    fun determine_varSMBratio(bg: Int, target_bg: Double, loop_wanted_smb: String): Double {   // let SMB delivery ratio increase from min to max depending on how much bg exceeds target
        val fix_SMB: Double = smb_delivery_ratio
        val lower_SMB = min(smb_delivery_ratio_min, smb_delivery_ratio_max)
        val higher_SMB = max(smb_delivery_ratio_min, smb_delivery_ratio_max)
        val higher_bg = target_bg + smb_delivery_ratio_bg_range
        var new_SMB: Double = fix_SMB
        if (smb_delivery_ratio_bg_range > 0) {
            new_SMB = lower_SMB + (higher_SMB - lower_SMB) * (bg - target_bg) / smb_delivery_ratio_bg_range
            new_SMB = max(lower_SMB, min(higher_SMB, new_SMB))   // cap if outside target_bg--higher_bg
        }
        if (loop_wanted_smb == "fullLoop") {                                // go for max impact
            consoleLog.add("SMB delivery ratio set to ${round(max(fix_SMB, new_SMB), 2)} as max of fixed and interpolated values")
            return max(fix_SMB, new_SMB)
        }

        if (smb_delivery_ratio_bg_range == 0.0) {                     // deactivated in SMB extended menu
            consoleLog.add("SMB delivery ratio set to fixed value ${round(fix_SMB, 2)}")
            return fix_SMB
        }
        if (bg <= target_bg) {
            consoleLog.add("SMB delivery ratio limited by minimum value ${round(lower_SMB, 2)}")
            return lower_SMB
        }
        if (bg >= higher_bg) {
            consoleLog.add("SMB delivery ratio limited by maximum value ${round(higher_SMB, 2)}")
            return higher_SMB
        }
        consoleLog.add("SMB delivery ratio set to interpolated value ${round(new_SMB, 2)}")
        return new_SMB
    }

    override fun addPreferenceScreen(preferenceManager: PreferenceManager, parent: PreferenceScreen, context: Context, requiredKey: String?) {
        if (requiredKey != null &&
            requiredKey != "absorption_smb_advanced" &&
            requiredKey != "activity_monitor" &&
            requiredKey != "auto_isf_settings" &&
            requiredKey != "smb_delivery_settings" &&
            requiredKey != "Libre_special_settings"
        ) return
        val category = PreferenceCategory(context)
        parent.addPreference(category)
        category.apply {
            key = "openapsautoisf_settings"
            title = rh.gs(R.string.openaps_auto_isf)
            initialExpandedChildrenCount = 0
            addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsMaxBasal, dialogMessage = R.string.openapsma_max_basal_summary, title = R.string.openapsma_max_basal_title))
            addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsSmbMaxIob, dialogMessage = R.string.openapssmb_max_iob_summary, title = R.string.openapssmb_max_iob_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseAutosens, title = R.string.openapsama_use_autosens))
            //addPreference(AdaptiveUnitPreference(ctx = context, unitKey = UnitDoubleKey.ApsLgsThreshold, dialogMessage = R.string.lgs_threshold_summary, title = R.string.lgs_threshold_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsSensitivityRaisesTarget, summary = R.string.sensitivity_raises_target_summary, title = R.string.sensitivity_raises_target_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsResistanceLowersTarget, summary = R.string.resistance_lowers_target_summary, title = R.string.resistance_lowers_target_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsAutoIsfHighTtRaisesSens, summary = R.string.high_temptarget_raises_sensitivity_summary, title = R.string.high_temptarget_raises_sensitivity_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsAutoIsfLowTtLowersSens, summary = R.string.low_temptarget_lowers_sensitivity_summary, title = R.string.low_temptarget_lowers_sensitivity_title))
            addPreference(AdaptiveUnitPreference(ctx = context, unitKey = UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget, dialogMessage = R.string.half_basal_exercise_target_summary, title = R.string.half_basal_exercise_target_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmb, summary = R.string.enable_smb_summary, title = R.string.enable_smb))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmbWithHighTt, summary = R.string.enable_smb_with_high_temp_target_summary, title = R.string.enable_smb_with_high_temp_target))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmbAlways, summary = R.string.enable_smb_always_summary, title = R.string.enable_smb_always))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmbWithCob, summary = R.string.enable_smb_with_cob_summary, title = R.string.enable_smb_with_cob))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmbWithLowTt, summary = R.string.enable_smb_with_temp_target_summary, title = R.string.enable_smb_with_temp_target))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseSmbAfterCarbs, summary = R.string.enable_smb_after_carbs_summary, title = R.string.enable_smb_after_carbs))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseUam, summary = R.string.enable_uam_summary, title = R.string.enable_uam))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ApsMaxSmbFrequency, title = R.string.smb_interval_summary))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ApsMaxMinutesOfBasalToLimitSmb, title = R.string.smb_max_minutes_summary))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ApsUamMaxMinutesOfBasalToLimitSmb, dialogMessage = R.string.uam_smb_max_minutes, title = R.string.uam_smb_max_minutes_summary))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ApsCarbsRequestThreshold, dialogMessage = R.string.carbs_req_threshold_summary, title = R.string.carbs_req_threshold))
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "absorption_smb_advanced"
                title = rh.gs(app.aaps.core.ui.R.string.advanced_settings_title)
                addPreference(
                    AdaptiveIntentPreference(
                        ctx = context,
                        intentKey = IntentKey.ApsLinkToDocs,
                        intent = Intent().apply { action = Intent.ACTION_VIEW; data = rh.gs(R.string.openapsama_link_to_preference_json_doc).toUri() },
                        summary = R.string.openapsama_link_to_preference_json_doc_txt
                    )
                )
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsAlwaysUseShortDeltas, summary = R.string.always_use_short_avg_summary, title = R.string.always_use_short_avg))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsMaxDailyMultiplier, dialogMessage = R.string.openapsama_max_daily_safety_multiplier_summary, title = R.string.openapsama_max_daily_safety_multiplier))
                addPreference(
                    AdaptiveDoublePreference(
                        ctx = context,
                        doubleKey = DoubleKey.ApsMaxCurrentBasalMultiplier,
                        dialogMessage = R.string.openapsama_current_basal_safety_multiplier_summary,
                        title = R.string.openapsama_current_basal_safety_multiplier
                    )
                )
            })
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "activity_monitor"
                title = rh.gs(R.string.activity_monitor_title)
                summary = rh.gs(R.string.activity_monitor_summary)
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ActivityMonitorDetection, summary = R.string.activity_monitor_summary, title = R.string.activity_monitor_title))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ActivityFastWeight, dialogMessage = R.string.activity_fast_weight_summary, title = R.string.activity_fast_weight_title))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ActivityLateWeight, dialogMessage = R.string.activity_late_weight_summary, title = R.string.activity_late_weight_title))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ActivityEffortCarryOn, dialogMessage = R.string.activity_effort_carry_on_summary, title = R.string.activity_effort_carry_on_title))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.InactivityScaleFactor, dialogMessage = R.string.inactivity_scale_factor_summary, title = R.string.inactivity_scale_factor_title))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ActivityMonitorOvernight, summary = R.string.ignore_inactivity_overnight_summary, title = R.string.ignore_inactivity_overnight_title))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ActivityMonitorIdleStart, summary = R.string.inactivity_idle_start_summary, title = R.string.inactivity_idle_start_title ))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ActivityMonitorIdleEnd, summary = R.string.inactivity_idle_end_summary, title = R.string.inactivity_idle_end_title ))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ActivityMonitorShowStepsFromSmartphone, summary = R.string.steps_graph_from_smartphone_summary, title = R.string.steps_graph_from_smartphone_title))
            })
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "auto_isf_settings"
                title = rh.gs(R.string.autoISF_settings_title)
                summary = rh.gs(R.string.autoISF_settings_summary)
                addPreference(preferenceManager.createPreferenceScreen(context).apply {
                    key = "Libre_special_settings"
                    title = "Libre special settings"  //rh.gs(R.string.smb_delivery_settings_title)
                    summary = "Calibrate and smooth Juggluco raw data"  //rh.gs(R.string.smb_delivery_settings_summary)
                    addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.FslCalibrationTrigger, summary = R.string.calibration_stops_smb_summary, title = R.string.calibration_stops_smb_title))
                    addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.FslCalibrationEnd, summary = R.string.calibration_enable_smb_summary, title = R.string.calibration_enable_smb_title))
                    addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsAutoIsfForce1MinuteRaw, summary = R.string.autoisf_force_1min_raw_summary, title = R.string.autoisf_force_1min_raw_title))
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.FslCalOffset, dialogMessage = R.string.fslCal_Offset_summary, title = R.string.fslCal_Offset_title))
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.FslCalSlope, dialogMessage = R.string.fslCal_Slope_summary, title = R.string.fslCal_Slope_title))
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.FslSmoothAlpha, dialogMessage = R.string.fsl_exp1_factor_summary, title = R.string.fsl_exp1_factor_title))
                    addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.MaintenanceCleanupDays, dialogMessage = R.string.MaintenanceCleanupDays_summary, title = R.string.MaintenanceCleanupDays_title))
                })
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsUseAutoIsfWeights, summary = R.string.openapsama_enable_autoISF, title = R.string.openapsama_enable_autoISF))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfMin, dialogMessage = R.string.openapsama_autoISF_min_summary, title = R.string.openapsama_autoISF_min))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfMax, dialogMessage = R.string.openapsama_autoISF_max_summary, title = R.string.openapsama_autoISF_max))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfBgAccelWeight, dialogMessage = R.string.openapsama_bgAccel_ISF_weight_summary, title = R.string.openapsama_bgAccel_ISF_weight))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfBgBrakeWeight, dialogMessage = R.string.openapsama_bgBrake_ISF_weight_summary, title = R.string.openapsama_bgBrake_ISF_weight))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfLowBgWeight, dialogMessage = R.string.openapsama_lower_ISFrange_weight_summary, title = R.string.openapsama_lower_ISFrange_weight))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfHighBgWeight, dialogMessage = R.string.openapsama_higher_ISFrange_weight_summary, title = R.string.openapsama_higher_ISFrange_weight))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfPpWeight, dialogMessage = R.string.openapsama_pp_ISF_weight_summary, title = R.string.openapsama_pp_ISF_weight))
                addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfDuraWeight, dialogMessage = R.string.openapsama_dura_ISF_weight_summary, title = R.string.openapsama_dura_ISF_weight))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.ApsAutoIsfIobThPercent, dialogMessage = R.string.openapsama_iob_threshold_percent_summary, title = R.string.openapsama_iob_threshold_percent))
                addPreference(preferenceManager.createPreferenceScreen(context).apply {
                    key = "smb_delivery_settings"
                    title = rh.gs(R.string.smb_delivery_settings_title)
                    summary = rh.gs(R.string.smb_delivery_settings_summary)
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfSmbDeliveryRatio, dialogMessage = R.string.openapsama_smb_delivery_ratio_summary, title = R.string.openapsama_smb_delivery_ratio))
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfSmbDeliveryRatioMin, dialogMessage = R.string.openapsama_smb_delivery_ratio_min_summary, title = R.string.openapsama_smb_delivery_ratio_min))
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfSmbDeliveryRatioMax, dialogMessage = R.string.openapsama_smb_delivery_ratio_max_summary, title = R.string.openapsama_smb_delivery_ratio_max))
                    addPreference(
                        AdaptiveDoublePreference(
                            ctx = context,
                            doubleKey = DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange,
                            dialogMessage = R.string.openapsama_smb_delivery_ratio_bg_range_summary,
                            title = R.string.openapsama_smb_delivery_ratio_bg_range
                        )
                    )
                    addPreference(AdaptiveDoublePreference(ctx = context, doubleKey = DoubleKey.ApsAutoIsfSmbMaxRangeExtension, dialogMessage = R.string.openapsama_smb_max_range_extension_summary, title = R.string.openapsama_smb_max_range_extension))
                    addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.ApsAutoIsfSmbOnEvenTarget, summary = R.string.enableSMB_EvenOn_OddOff_always_summary, title = R.string.enableSMB_EvenOn_OddOff_always))
                })
             })
        }
    }
}
