package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.data.aps.SMBDefaults
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.SC
import app.aaps.core.interfaces.aps.ActivityCurveHistory
import app.aaps.core.interfaces.aps.ActivityEffortHistory
import app.aaps.core.interfaces.aps.ActivityMultiplierHistory
import app.aaps.core.interfaces.aps.ActivityWorkout
import app.aaps.core.interfaces.aps.ActivityWorkouts
import app.aaps.core.interfaces.aps.GlucoseStatusAutoIsf
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.automation.AutomationStateInterface
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profiling.Profiler
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.utils.MidnightUtils
import app.aaps.plugins.aps.openAPSSMB.StepService
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Single
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class OpenAPSAutoISFPluginTest : TestBaseWithProfile() {

    @Mock lateinit var constraintChecker: ConstraintsChecker
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var glucoseStatusProvider: GlucoseStatusProvider
    @Mock lateinit var determineBasalSMB: DetermineBasalAutoISF
    @Mock lateinit var bgQualityCheck: BgQualityCheck
    @Mock lateinit var profiler: Profiler
    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var automationStateService: AutomationStateInterface
    @Mock lateinit var activityMultiplierHistory: ActivityMultiplierHistory
    @Mock lateinit var activityCurveHistory: ActivityCurveHistory
    @Mock lateinit var activityEffortHistory: ActivityEffortHistory
    private lateinit var openAPSAutoISFPlugin: OpenAPSAutoISFPlugin

    /** A profile whose basal rate clears 24 mg/dL an hour: 1 U/h at an ISF of 24 mg/dL/U. */
    private fun stubProfileClearing24() {
        val profile: Profile = mock()
        whenever(profile.getBasal(any())).thenReturn(1.0)
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(24.0)
        whenever(profileFunction.getProfile(any<Long>())).thenReturn(profile)
    }

    @BeforeEach fun prepare() {
        openAPSAutoISFPlugin = OpenAPSAutoISFPlugin(
            aapsLogger, rxBus, constraintChecker, rh, profileFunction, profileUtil, config, activePlugin,
            iobCobCalculator, hardLimits, preferences, dateUtil, processedTbrEbData, persistenceLayer, glucoseStatusProvider,
            bgQualityCheck, uiInteraction, determineBasalSMB, profiler,
            GlucoseStatusCalculatorAutoIsf(aapsLogger, iobCobCalculator, dateUtil, deltaCalculator), apsResultProvider
        )
        // the CGM lag the activity curve shows its uptake through: the insulin model's own setting, its default here
        whenever(preferences.get(DoubleKey.InsulinTrafficJamCgmLag)).thenReturn(8.0)
        openAPSAutoISFPlugin.automationStateService = automationStateService
        openAPSAutoISFPlugin.activityMultiplierHistory = activityMultiplierHistory
        openAPSAutoISFPlugin.activityCurveHistory = activityCurveHistory
        openAPSAutoISFPlugin.activityEffortHistory = activityEffortHistory
        openAPSAutoISFPlugin.context = context
        openAPSAutoISFPlugin.aapsSchedulers = aapsSchedulers
        // no runs of the activity curve recorded yet, and no temp targets
        whenever(preferences.get(StringNonKey.ActivityCurveRuns)).thenReturn("")
        whenever(persistenceLayer.getTemporaryTargetDataFromTime(any(), any())).thenReturn(Single.just(emptyList()))
    }

    @Test
    fun specialEnableConditionTest() {
        whenever(config.isEngineeringMode()).thenReturn(true)
        whenever(config.isDev()).thenReturn(true)
        assertThat(openAPSAutoISFPlugin.specialEnableCondition()).isTrue()
    }

    @Test
    fun specialShowInListConditionTest() {
        assertThat(openAPSAutoISFPlugin.specialShowInListCondition()).isTrue()
    }

    @Test
    fun preferenceScreenTest() {
        val screen = preferenceManager.createPreferenceScreen(context)
        openAPSAutoISFPlugin.addPreferenceScreen(preferenceManager, screen, context, null)
        assertThat(screen.preferenceCount).isGreaterThan(0)
    }

    @Suppress("KotlinConstantConditions")
    @Test
    fun activityMonitor() {
        //`when`(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)).thenReturn(0)
        // TODO without being able to provide tests data for phone_moved most tests are useless
        //`when`(PhoneMovementDetector.phoneMoved()).thenReturn(false)
        StepService.clear()
        stubProfileClearing24()
        whenever(preferences.get(StringNonKey.ActivityCurveState)).thenReturn("")
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn("")
        whenever(preferences.get(DoubleKey.ActivityFastWeight)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.ActivityLateWeight)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.InactivityScaleFactor)).thenReturn(1.5)
        whenever(preferences.get(BooleanKey.ActivityMonitorOvernight)).thenReturn(false)
        whenever(preferences.get(IntKey.ActivityMonitorIdleStart)).thenReturn(22)
        whenever(preferences.get(IntKey.ActivityMonitorIdleEnd)).thenReturn(6)
        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(false)

        assertThat(openAPSAutoISFPlugin.activityMonitor(true, 80.0, 90.0, 2)).isEqualTo(1.0) // not selected in preferences

        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(true)
        assertThat(openAPSAutoISFPlugin.activityMonitor(true, 80.0, 90.0, 2)).isEqualTo(1.0) // Temp Target
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 80.0, 90.0, 2)).isEqualTo(1.0) // bg < target
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(1.0) // bg > target
        //whenever(PhoneMovementDetector.phoneMoved()).thenReturn(true)
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(1.0) // sleeping hours
        whenever(preferences.get(IntKey.ActivityMonitorIdleStart)).thenReturn(3)
        // assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(1.3) // inactivity; disable phoneMoved first for this to work !!
        //whenever(StepService.getRecentStepCount5Min()).thenReturn(500)
        // assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.85) // activity

        // With "steps from smartphone" off the watch's steps count: the phone's are left out
        val now = System.currentTimeMillis()
        StepService.recordStepCount(10_000, now - 31 * 60_000L)
        for (i in 1..30) StepService.recordStepCount(10_000 + 110 * i, now - (31 - i) * 60_000L)  // 110 steps a minute
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(1.0)
        // A 30-minute brisk walk on the watch that just ended: the activity curve applies, though the phone has not moved lately
        whenever(preferences.get(StringNonKey.ActivityCurveState)).thenReturn("")
        val lastMinute = StepService.currentMinute() - 1
        StepService.recordWatchMinutes(lastMinute, List(30) { 110 })
        // the basal rate and the ISF take the recovery part, while the effort is counted as insulin activity apart
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.97)
        verify(preferences, atLeastOnce()).put(DoubleKey.ActivityMonitorIsfRatio, 0.97)
        val walkForecast = openAPSAutoISFPlugin.lastEffortForecast!!
        assertThat(walkForecast[0]).isWithin(0.1).of(57.8)                                    // mg/dL an hour, as the CGM shows it
        assertThat(EffortAccounting.toCome(walkForecast)).isWithin(0.3).of(17.3)              // mg/dL still to come
        assertThat(EffortAccounting.toCome(walkForecast) / walkForecast[0] * 60.0).isWithin(0.1).of(18.0)  // minutes' worth
        // what it leaves for the loop to record gives the same ratios back, and with other settings other ones: the
        // monitor is on, and the phone not carried lately sets no inactivity beside the curve
        val walkRun = openAPSAutoISFPlugin.lastCurveRun!!
        assertThat(walkRun.otherwise).isEqualTo(1.0)
        assertThat(ActivityCurve.applied(walkRun.pools, walkRun.otherwise, ActivityCurve.Settings(1.0, 1.0))).isEqualTo(0.97)
        assertThat(ActivityCurve.appliedEffort(walkRun.pools, walkRun.otherwise, ActivityCurve.Settings(1.0, 1.0))).isWithin(1e-9).of(walkForecast[0])
        // one ratio now serves the basal rate, the ISF and iobTH alike
        clearInvocations(preferences)
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.97)
        verify(preferences).put(DoubleKey.ActivityMonitorIsfRatio, 0.97)
        verify(preferences).put(DoubleKey.ActivityMonitorRatio, 0.97)
        assertThat(openAPSAutoISFPlugin.activityMonitor(true, 99.0, 120.0, 2)).isEqualTo(1.0) // a high temp target sets it instead
        assertThat(openAPSAutoISFPlugin.lastCurveRun!!.otherwise).isNull()                    // and no settings change that
        assertThat(openAPSAutoISFPlugin.lastEffortForecast).isNull()                          // so no uptake is counted either
        // A workout marked by hand 20 minutes ago, with no steps at all: the curve applies all the same
        StepService.clear()
        whenever(preferences.get(StringNonKey.ActivityCurveState)).thenReturn("")
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(1.0)
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkout(now - 20 * 60_000L, now + 70 * 60_000L, 1.0).encode())
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.98) // a little recovery so far
        assertThat(openAPSAutoISFPlugin.lastEffortForecast!![0]).isGreaterThan(30.0)           // and the uptake is counted
        // 30 minutes of a workout counted (the watch's 10 minutes are still awaited): at 1 the muscle takes up glucose
        // now; at 1.6, hard, the liver makes up for it and it is all still to come
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkout(now - 40 * 60_000L, now + 50 * 60_000L, 1.0).encode())
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.95)
        assertThat(openAPSAutoISFPlugin.lastEffortForecast!![0]).isGreaterThan(80.0)
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkout(now - 40 * 60_000L, now + 50 * 60_000L, 1.6).encode())
        assertThat(openAPSAutoISFPlugin.activityMonitor(false, 99.0, 90.0, 2)).isEqualTo(0.93)
        verify(preferences, atLeastOnce()).put(DoubleKey.ActivityMonitorIsfRatio, 0.93)
        val hard = openAPSAutoISFPlugin.lastEffortForecast!!
        // the liver covers it now; what the sensor still shows is the trace of the first minutes, before the adrenaline
        // had caught up with the workout's intensity
        assertThat(hard[0]).isLessThan(5.0)
        assertThat(EffortAccounting.toCome(hard)).isGreaterThan(10.0)                         // and it comes after
        StepService.clear()
    }

    @Test
    fun aSickDayDividesTheIsfAndTheCarbRatioAsAProfilePercentageWould() {
        val hour = 3_600_000L
        val profile = ProfileSealed.EPS(effectiveProfileSwitch, activePlugin)
        assertThat(openAPSAutoISFPlugin.supportsSickDays()).isTrue()
        assertThat(openAPSAutoISFPlugin.supportsDynamicIc()).isTrue()
        // none running: the profile's own
        assertThat(openAPSAutoISFPlugin.sickDayFactorAt(now)).isEqualTo(1.0)
        assertThat(openAPSAutoISFPlugin.getIc(now, profile)).isNull()
        assertThat(openAPSAutoISFPlugin.getIsfMgdl(profile, "test")).isNull()
        // 125% from an hour ago for a day: the ISF and the carb ratio divided by 1.25, now and at a past time it ran
        whenever(preferences.get(StringNonKey.SickDays)).thenReturn(SickDays.NONE.started(now - hour, 125).encode())
        assertThat(openAPSAutoISFPlugin.sickDayFactorAt(now)).isEqualTo(1.25)
        assertThat(openAPSAutoISFPlugin.getIsfMgdl(profile, "test")).isWithin(1e-9).of(profile.getProfileIsfMgdl() / 1.25)
        val inIt = now - hour / 2
        assertThat(openAPSAutoISFPlugin.getIc(inIt, profile)).isWithin(1e-9).of(profile.getIcTimeFromMidnight(MidnightUtils.secondsFromMidnight(inIt)) / 1.25)
        assertThat(openAPSAutoISFPlugin.getIc(profile)).isWithin(1e-9).of(profile.getIcTimeFromMidnight(MidnightUtils.secondsFromMidnight(now)) / 1.25)
        // before it started: the profile's own
        assertThat(openAPSAutoISFPlugin.getIc(now - 2 * hour, profile)).isNull()
    }

    @Test
    fun theHomeScreenShowsARunningSickDayUntilSwitchedOff() {
        whenever(rh.gs(eq(app.aaps.core.ui.R.string.sick_day_since), any(), any())).thenReturn("Sick day 130% since this morning")
        val sickDay = SickDays.SickDay(now - 3_600_000L, SickDays.OPEN_END, 130)
        openAPSAutoISFPlugin.notifySickDay(sickDay, sickDay.start)
        openAPSAutoISFPlugin.notifySickDay(sickDay, sickDay.start)          // set once, not on every loop run
        verify(uiInteraction).addNotification(Notification.SICK_DAY, "Sick day 130% since this morning", Notification.INFO)
        openAPSAutoISFPlugin.notifySickDay(null, now)                       // none runs any more: taken away, once
        openAPSAutoISFPlugin.notifySickDay(null, now)
        verify(uiInteraction).dismissNotification(Notification.SICK_DAY)
    }

    @Test
    fun iobThTakesTheRatioTheIsfTakes() {
        // during activity the curve's recovery part (here 0.86), not the whole ratio at the floor (0.5): the effort part
        // is glucose the muscle takes up without insulin, which the cut basal rate already allows for
        whenever(preferences.get(DoubleKey.ActivityMonitorIsfRatio)).thenReturn(0.86)
        assertThat(openAPSAutoISFPlugin.iobThRatio(0.5, monitorApplies = true)).isEqualTo(0.86)
        // a temp target's ratio, as before
        assertThat(openAPSAutoISFPlugin.iobThRatio(0.8, monitorApplies = false)).isEqualTo(0.8)
    }

    @Test
    fun withinISFLimitsTest() {
        val autoIsfMin = 0.7
        val autoIsfMax = 1.2
        var sens = 1.1  // from Autosens
        val originSens = ""
        var ttSet = false
        var exerciseModeActive = false
        var resistanceModeActive = false
        val targetBg = 120.0
        val normalTarget = Constants.NORMAL_TARGET_MGDL
        var stepActivityDetected = false
        val stepInactivityDetected = false
        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(false)

        assertThat(openAPSAutoISFPlugin.withinISFlimits(1.7, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(1.2) // upper limit
        assertThat(openAPSAutoISFPlugin.withinISFlimits(0.5, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(0.7) // lower limit
        sens = 1.5  // from Autosens
        assertThat(openAPSAutoISFPlugin.withinISFlimits(1.7, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(1.5) // autosens 1.5 wins
        sens = 0.5  // from Autosens
        assertThat(openAPSAutoISFPlugin.withinISFlimits(0.5, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(0.5) // autosens 0.5 wins
        exerciseModeActive = true
        assertThat(openAPSAutoISFPlugin.withinISFlimits(0.5, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(0.35) // exercise mode
        stepActivityDetected = true
        assertThat(openAPSAutoISFPlugin.withinISFlimits(0.5, autoIsfMin, autoIsfMax, sens, exerciseModeActive, resistanceModeActive, stepActivityDetected, stepInactivityDetected)).isEqualTo(0.35) // Activity mode
    }

    @Test
    fun determine_varSMBRatioTest() {
        whenever(preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatio)).thenReturn(0.55)
        whenever(preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMin)).thenReturn(0.4)
        whenever(preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMax)).thenReturn(0.6)
        whenever(preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange)).thenReturn(20.0)
        //whenever(preferences.get(DoubleKey.ApsAutoIsfSmbMaxRangeExtension)).thenReturn(1.0)

        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(100, 90.0, "fullLoop")).isEqualTo(0.55)
        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(180, 90.0, "fullLoop")).isEqualTo(0.6)
        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(100, 90.0, "enforced")).isEqualTo(0.5)
        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(80, 90.0, "enforced")).isEqualTo(0.4)
        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(180, 90.0, "enforced")).isEqualTo(0.6)
        whenever(preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange)).thenReturn(0.0)
        assertThat(openAPSAutoISFPlugin.determine_varSMBratio(180, 90.0, "enforced")).isEqualTo(0.55)
    }

    @Test
    fun interpolateTest() {
        // AutoIsfCurve: linear between (50, -0.57) (60, -0.28) (70, -0.16) (80, -0.06) (90, 0) (150, 0) (200, 0.11) (300, 0.25),
        // extended linearly beyond both ends. bg_ISF applies its weights to this; the curve no longer reads them.
        assertThat(openAPSAutoISFPlugin.interpolate(45.0)).isWithin(1e-9).of(-0.715)
        assertThat(openAPSAutoISFPlugin.interpolate(55.0)).isWithin(1e-9).of(-0.425)
        assertThat(openAPSAutoISFPlugin.interpolate(100.0)).isEqualTo(0.0)
        assertThat(openAPSAutoISFPlugin.interpolate(130.0)).isEqualTo(0.0)
        assertThat(openAPSAutoISFPlugin.interpolate(200.0)).isEqualTo(0.11)
        assertThat(openAPSAutoISFPlugin.interpolate(230.0)).isWithin(1e-9).of(0.152)
        assertThat(openAPSAutoISFPlugin.interpolate(400.0)).isWithin(1e-9).of(0.39)
    }

    @Test
    fun loop_smbTest() {
        val profile = OapsProfileAutoIsf(
            dia = 0.0, // not used
            min_5m_carbimpact = 0.0, // not used
            max_iob = 10.0,
            max_daily_basal = 0.5,
            max_basal = 0.0,
            min_bg = 90.0,
            max_bg = 90.0,
            target_bg = 90.0,
            carb_ratio = 10.0,
            sens = 100.0,
            autosens_adjust_targets = false, // not used
            max_daily_safety_multiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier),
            current_basal_safety_multiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier),
            lgsThreshold = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsLgsThreshold)).toInt(),
            high_temptarget_raises_sensitivity = false,
            low_temptarget_lowers_sensitivity = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens), // was false,
            sensitivity_raises_target = preferences.get(BooleanKey.ApsSensitivityRaisesTarget),
            resistance_lowers_target = preferences.get(BooleanKey.ApsResistanceLowersTarget),
            adv_target_adjustments = SMBDefaults.adv_target_adjustments,
            exercise_mode = SMBDefaults.exercise_mode,
            half_basal_exercise_target = preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget),
            activity_detection = preferences.get(BooleanKey.ApsActivityDetection),
            recent_steps_5_minutes  = 5,
            recent_steps_10_minutes = 10,
            recent_steps_15_minutes = 15,
            recent_steps_30_minutes = 30,
            recent_steps_60_minutes = 60,
            phone_moved = false,
            time_since_start = 120,
            now = 15,
            maxCOB = SMBDefaults.maxCOB,
            skip_neutral_temps = false,
            remainingCarbsCap = SMBDefaults.remainingCarbsCap,
            enableUAM = false,
            A52_risk_enable = SMBDefaults.A52_risk_enable,
            SMBInterval = preferences.get(IntKey.ApsMaxSmbFrequency),
            enableSMB_with_COB = true,
            enableSMB_with_temptarget = true,
            allowSMB_with_high_temptarget = false,
            enableSMB_always = true,
            enableSMB_after_carbs = true,
            maxSMBBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb),
            maxUAMSMBBasalMinutes = preferences.get(IntKey.ApsUamMaxMinutesOfBasalToLimitSmb),
            bolus_increment = 0.1,
            carbsReqThreshold = preferences.get(IntKey.ApsCarbsRequestThreshold),
            current_basal = activePlugin.activePump.baseBasalRate,
            temptargetSet = true,
            autosens_max = preferences.get(DoubleKey.AutosensMax),
            out_units = "mg/dl",
            variable_sens = 111.1,
            autoISF_version = "3.2.0",
            enable_autoISF = false,
            autoISF_max = 1.5,
            autoISF_min = 0.7,
            bgAccel_ISF_weight = 0.0,
            bgBrake_ISF_weight = 0.0,
            pp_ISF_weight = 0.0,
            lower_ISFrange_weight = 0.0,
            higher_ISFrange_weight = 0.0,
            dura_ISF_weight = 0.0,
            smb_delivery_ratio = 0.5,
            smb_delivery_ratio_min = 0.6,
            smb_delivery_ratio_max = 1.0,
            smb_delivery_ratio_bg_range = 0.0,
            smb_max_range_extension = 1.0,
            enableSMB_EvenOn_OddOff_always = true,
            iob_threshold_percent = 100,
            profile_percentage = 100
        )
        assertThat(openAPSAutoISFPlugin.loop_smb(false, profile, 11.0, false, 11.1)).isEqualTo("AAPS")
        whenever(preferences.get(BooleanKey.ApsAutoIsfSmbOnEvenTarget)).thenReturn(true)
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("fullLoop")
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, true, 10.1)).isEqualTo("iobTH")
        // SMBs stop at 95% of iobTH, below iobTH itself, and resume below it
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 9.6, true, 10.0)).isEqualTo("iobTH")
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 9.4, true, 10.0)).isEqualTo("fullLoop")
        profile.target_bg = 122.0
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("enforced")
        profile.target_bg = 91.8    //5.1
        profile.out_units = "mmol/L"
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("blocked")
        profile.target_bg = 149.4   //8.3
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("blocked")
        profile.target_bg = 147.6   //8.2
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("enforced")
        profile.target_bg = 145.8   //8.1
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("blocked")
        profile.target_bg = 144.0   //8.0
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("enforced")
        whenever(preferences.get(BooleanKey.ApsAutoIsfSmbOnEvenTarget)).thenReturn(false)
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 11.0, false, 11.1)).isEqualTo("AAPS")
        // iobTH holds without SMB on even targets too
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 9.6, true, 10.0)).isEqualTo("iobTH")
        assertThat(openAPSAutoISFPlugin.loop_smb(true, profile, 9.4, true, 10.0)).isEqualTo("AAPS")
    }

    @Test
    fun theFirstTwoDaysAreWorkedOutFromTheStoredStepCounts() {
        val fiveMinutes = 300_000L
        val hour = 3_600_000L
        val now = 1_700_000_100_000L / fiveMinutes * fiveMinutes
        stubProfileClearing24()
        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(true)
        // a 30-minute walk at 110 steps a minute that ended about 3 hours ago, from the watch: its 6 blocks of 5 minutes,
        // each counted in a record taken in the block after it, centred on the 5-minute marks
        val walkBlock = now / fiveMinutes - 40
        val counts = (0L until 6L).map { k ->
            SC(duration = fiveMinutes, timestamp = (walkBlock + k + 1) * fiveMinutes, steps5min = 550, steps10min = 0, steps15min = 0, steps30min = 0, steps60min = 0, steps180min = 0, device = "watch")
        }
        whenever(persistenceLayer.getStepsCountFromTimeToTime(any(), any())).thenReturn(counts)
        whenever(activityCurveHistory.entries(any(), any())).thenReturn(emptyList())
        // the basal ratio the loop recorded: inactivity a day ago, the walk's activity from its start until an hour ago,
        // then a high temp target, over which the loop recorded none
        val walkStart = (walkBlock * 5 - 2) * 60_000L
        val inactivity = (now - 24 * hour) until (now - 23 * hour)
        whenever(activityMultiplierHistory.multiplierAt(any())).thenAnswer {
            val time = it.getArgument<Long>(0)
            when {
                time in inactivity                    -> 1.3
                time >= walkStart && time < now - hour -> 0.5
                else                                   -> 1.0
            }
        }
        whenever(activityEffortHistory.firstTime()).thenReturn(null)   // a mock's Long? reads as 0, not as nothing
        openAPSAutoISFPlugin.backfillActivityHistory(now, ActivityCurve.Settings(1.0, 1.0))

        // the graph's ISF ratio, every 5 minutes of the two days before now, the history having nothing yet
        val captor = argumentCaptor<List<ActivityCurveHistory.Entry>>()
        verify(activityCurveHistory).addEarlier(captor.capture())
        val entries = captor.firstValue
        assertThat(entries).hasSize(48 * 12)
        assertThat(entries.first().time).isEqualTo(now - ActivityCurveHistory.KEEP_MS)
        assertThat(entries.last().time).isEqualTo(now - fiveMinutes)
        // before the walk the basal ratio itself: inactivity's, which the ISF took too, and 1 where the monitor applied none
        for (e in entries.filter { it.time < walkStart }) assertThat(e.isfRatio).isEqualTo(if (e.time in inactivity) 1.3 else 1.0)
        // from the walk on, while the basal rate took the activity's ratio, the curve's ISF ratio: that of a brisk walk
        // near its end and still two hours on
        assertThat(entries.first { it.time == (walkBlock + 5) * fiveMinutes }.isfRatio).isEqualTo(0.97)
        assertThat(entries.first { it.time == now - hour - fiveMinutes }.isfRatio).isEqualTo(0.97)
        // and the curve's own while the temp target held too: a target is not a basal need, so the stretch is not left
        // out; the recovery fades over that hour, from 0.97 toward 1
        for (e in entries.filter { it.time >= now - hour }) {
            assertThat(e.isfRatio).isAtLeast(0.97)
            assertThat(e.isfRatio).isLessThan(1.0)
        }

        // and the runs to work the ratios out again from, as many: the curve's pools, what the basal rate clears, and what
        // the monitor set beside the curve, as far as the loop's record tells
        val runs = openAPSAutoISFPlugin.activityCurveRuns.runs()
        assertThat(runs.map { it.time }).isEqualTo(entries.map { it.time })
        for (r in runs) {
            val expected = when {
                r.time in inactivity                     -> 1.3   // inactivity's ratio, set where the curve gave none
                r.time >= walkStart && r.time < now - hour -> 1.0 // the curve's applied: what the monitor set beside it is not known
                else                                     -> 1.0   // the monitor on, with nothing to set
            }
            assertThat(r.otherwise).isEqualTo(expected)
        }
        // the walk's pools: worked out again with the same settings they give what the loop applied then
        val walkEnd = runs.first { it.time == (walkBlock + 5) * fiveMinutes }
        assertThat(ActivityCurve.applied(walkEnd.pools, walkEnd.otherwise, ActivityCurve.Settings(1.0, 1.0))).isEqualTo(0.97)
        // and the uptake the deviations take off: none where the loop cut the basal rate for it instead, which the
        // insulin engine still counts against, and the curve's own elsewhere, here the walk's last traces
        val efforts = argumentCaptor<List<ActivityEffortHistory.Entry>>()
        verify(activityEffortHistory).addEarlier(efforts.capture())
        assertThat(efforts.firstValue.map { it.time }).isEqualTo(entries.map { it.time })
        for (e in efforts.firstValue) {
            val cut = e.time in inactivity || (e.time >= walkStart && e.time < now - hour)
            if (cut) assertThat(e.uptake).isEqualTo(0.0) else assertThat(e.uptake).isAtLeast(0.0)
        }
        assertThat(efforts.firstValue.maxOf { it.uptake }).isLessThan(1.0)   // the walk itself is counted nowhere here
        // once there, they are not worked out a second time
        clearInvocations(activityCurveHistory)
        whenever(activityCurveHistory.entries(any(), any())).thenReturn(entries)
        openAPSAutoISFPlugin.backfillActivityHistory(now, ActivityCurve.Settings(1.0, 1.0))
        verify(activityCurveHistory, never()).addEarlier(any())
        assertThat(openAPSAutoISFPlugin.activityCurveRuns.runs()).isEqualTo(runs)
    }

    @Test
    fun afterAnInstallTheTwoDaysComeFromTheStepCountsAlone() {
        // a new install: the loop's own records are gone with the preferences, while the step counts stay in the database
        val fiveMinutes = 300_000L
        val now = 1_700_000_100_000L / fiveMinutes * fiveMinutes
        stubProfileClearing24()
        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(true)
        val walkBlock = now / fiveMinutes - 40      // a 30-minute walk at 110 steps a minute, about 3 hours ago
        whenever(persistenceLayer.getStepsCountFromTimeToTime(any(), any())).thenReturn(
            (0L until 6L).map { k ->
                SC(
                    duration = fiveMinutes, timestamp = (walkBlock + k + 1) * fiveMinutes, steps5min = 550, steps10min = 0,
                    steps15min = 0, steps30min = 0, steps60min = 0, steps180min = 0, device = "watch"
                )
            }
        )
        whenever(activityCurveHistory.entries(any(), any())).thenReturn(emptyList())
        whenever(activityEffortHistory.firstTime()).thenReturn(null)
        // nothing recorded: multiplierAt gives 1 for every minute, as it does where no stretch was ever applied
        whenever(activityMultiplierHistory.multiplierAt(any())).thenReturn(1.0)
        val recalculations = ArrayList<Long>()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculations.add(it.oldDataTimestamp) }
        openAPSAutoISFPlugin.backfillActivityHistory(now, ActivityCurve.Settings(1.0, 1.0))

        // the ISF ratio of the two days is the curve's own, worked out from those step counts: the walk's recovery shows
        val isf = argumentCaptor<List<ActivityCurveHistory.Entry>>()
        verify(activityCurveHistory).addEarlier(isf.capture())
        val entries = isf.firstValue
        assertThat(entries).hasSize(48 * 12)
        val atWalkEnd = entries.first { it.time == (walkBlock + 6) * fiveMinutes }
        assertThat(atWalkEnd.isfRatio).isLessThan(1.0)
        assertThat(entries.filter { it.time < walkBlock * fiveMinutes }.map { it.isfRatio }.distinct()).containsExactly(1.0)
        // and the uptake the deviations take off is the walk's own
        val efforts = argumentCaptor<List<ActivityEffortHistory.Entry>>()
        verify(activityEffortHistory).addEarlier(efforts.capture())
        assertThat(efforts.firstValue.first { it.time == (walkBlock + 6) * fiveMinutes }.uptake).isGreaterThan(10.0)
        // the basal rate the body needed, for every slot, so that the engine counts the basal the loop held back
        val basal = argumentCaptor<List<Pair<Long, Double>>>()
        verify(activityMultiplierHistory).addEarlier(basal.capture())
        assertThat(basal.firstValue.map { it.first }).isEqualTo(entries.map { it.time })
        assertThat(basal.firstValue.first { it.first == (walkBlock + 6) * fiveMinutes }.second).isLessThan(1.0)
        assertThat(basal.firstValue.first { it.first == (walkBlock - 20) * fiveMinutes }.second).isEqualTo(1.0)
        // and the insulin on board and the deviations of those two days are worked out again from the first slot
        assertThat(recalculations).containsExactly(now - ActivityCurveHistory.KEEP_MS)
    }

    @Test
    fun theBasalRatioIsWorkedOutWhetherOrNotAutoIsfRan() {
        val fiveMinutes = 300_000L
        val now = 1_700_000_100_000L / fiveMinutes * fiveMinutes
        stubProfileClearing24()
        whenever(preferences.get(BooleanKey.ApsActivityDetection)).thenReturn(true)
        val walkBlock = now / fiveMinutes - 40
        whenever(persistenceLayer.getStepsCountFromTimeToTime(any(), any())).thenReturn(
            (0L until 6L).map { k ->
                SC(
                    duration = fiveMinutes, timestamp = (walkBlock + k + 1) * fiveMinutes, steps5min = 550, steps10min = 0,
                    steps15min = 0, steps30min = 0, steps60min = 0, steps180min = 0, device = "watch"
                )
            }
        )
        whenever(activityCurveHistory.entries(any(), any())).thenReturn(emptyList())
        whenever(activityEffortHistory.firstTime()).thenReturn(null)
        whenever(activityMultiplierHistory.multiplierAt(any())).thenReturn(1.0)
        // AutoISF left no values in the database for those days, from a build that wrote none or a loop that was not running
        whenever(persistenceLayer.getAutoIsfValuesFromTimeToTime(any(), any())).thenReturn(emptyList())
        val recalculations = ArrayList<Long>()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculations.add(it.oldDataTimestamp) }
        openAPSAutoISFPlugin.backfillActivityHistory(now, ActivityCurve.Settings(1.0, 1.0))
        // the curve says what the basal need was, whatever was delivering then: the walk's recovery shows all the same
        val basal = argumentCaptor<List<Pair<Long, Double>>>()
        verify(activityMultiplierHistory).addEarlier(basal.capture())
        assertThat(basal.firstValue.first { it.first == (walkBlock + 6) * fiveMinutes }.second).isLessThan(1.0)
        verify(activityCurveHistory).addEarlier(any())
        assertThat(recalculations).containsExactly(now - ActivityCurveHistory.KEEP_MS)
    }

    @Test
    fun nothingIsWorkedOutWhileTheLoopsOwnRecordsCoverTheTwoDays() {
        val now = 1_700_000_100_000L
        val before = now - ActivityCurveHistory.KEEP_MS - 300_000L
        whenever(activityCurveHistory.entries(any(), any())).thenReturn(listOf(ActivityCurveHistory.Entry(before, 1.0)))
        whenever(activityEffortHistory.firstTime()).thenReturn(before)
        openAPSAutoISFPlugin.activityCurveRuns.record(ActivityCurveRuns.Run(before, ActivityCurve.State(), 1.0))
        openAPSAutoISFPlugin.backfillActivityHistory(now, ActivityCurve.Settings(1.0, 1.0))
        verify(activityCurveHistory, never()).addEarlier(any())
        verify(persistenceLayer, never()).getStepsCountFromTimeToTime(any(), any())
        assertThat(openAPSAutoISFPlugin.activityCurveRuns.runs()).hasSize(1)
    }

    /**
     * Runs of the activity curve every 5 minutes from [t0] + 5 minutes for two and a half hours: a brisk 30-minute walk
     * (110 steps a minute) and the two hours after it, the monitor on. The 29th run had a temp target set the ratio
     * instead; at the 30th, inactivity's ratio was 1.3 beside the curve.
     */
    private fun walkRuns(t0: Long): List<ActivityCurveRuns.Run> {
        val walk = (1L..30L).map { it to 110 }
        return (1..30).map { k ->
            val pools = ActivityCurve.advance(0L, ActivityCurve.State(), 5L * k + 1, walk, cgmLag = 8.0).second
            ActivityCurveRuns.Run(t0 + k * 300_000L, pools, when (k) { 29 -> null; 30 -> 1.3; else -> 1.0 })
        }
    }

    private fun stubActivitySettings(fastWeight: Double, lateWeight: Double) {
        whenever(preferences.get(DoubleKey.ActivityFastWeight)).thenReturn(fastWeight)
        whenever(preferences.get(DoubleKey.ActivityLateWeight)).thenReturn(lateWeight)
    }

    @Test
    fun aChangedWeightOrFloorWorksTheRatiosOutAgainAndHasTheIobRecalculated() {
        val t0 = 1_700_000_100_000L / 300_000L * 300_000L
        val runs = walkRuns(t0)
        runs.forEach { openAPSAutoISFPlugin.activityCurveRuns.record(it) }
        val recalculations = ArrayList<Long>()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculations.add(it.oldDataTimestamp) }
        val basal = argumentCaptor<List<Pair<Long, Double>>>()
        val isf = argumentCaptor<List<ActivityCurveHistory.Entry>>()
        val effort = argumentCaptor<List<ActivityEffortHistory.Entry>>()

        // with the settings the loop ran on: what it applied then
        stubActivitySettings(1.0, 1.0)
        openAPSAutoISFPlugin.recomputeActivityHistory()
        verify(activityMultiplierHistory).replace(basal.capture())
        verify(activityCurveHistory).replace(isf.capture())
        verify(activityEffortHistory).replace(effort.capture())
        assertThat(basal.lastValue.map { it.first }).isEqualTo(runs.map { it.time })
        assertThat(isf.lastValue.map { it.time }).isEqualTo(runs.map { it.time })
        assertThat(effort.lastValue.map { it.time }).isEqualTo(runs.map { it.time })
        assertThat(basal.lastValue[5].second).isEqualTo(0.97)                       // the walk's end: the recovery part
        assertThat(isf.lastValue[5].isfRatio).isEqualTo(0.97)                       // which the ISF takes too
        // and the uptake the CGM shows, counted as insulin: worked out again from the recorded pools at the lag in force,
        // which is within 1% of the 57.81 the loop itself saw once the stage has caught up with the record's start
        assertThat(effort.lastValue[5].uptake).isWithin(0.01).of(58.37)
        assertThat(basal.lastValue[28].second).isEqualTo(1.0)                       // the temp target's run: none
        assertThat(isf.lastValue[28].isfRatio).isEqualTo(1.0)
        assertThat(effort.lastValue[28].uptake).isEqualTo(0.0)
        assertThat(isf.lastValue[29].isfRatio).isEqualTo(0.97)                      // two hours on the curve's still
        // and the insulin on board, the deviations and the graphs are worked out again from the first run on
        assertThat(recalculations).containsExactly(t0 + 300_000L)
        val atWeightOne = isf.lastValue
        // a higher effort weight: more uptake counted, the ratios unchanged
        stubActivitySettings(2.0, 1.0)
        openAPSAutoISFPlugin.recomputeActivityHistory()
        verify(activityEffortHistory, times(2)).replace(effort.capture())
        verify(activityCurveHistory, times(2)).replace(isf.capture())
        assertThat(effort.lastValue[5].uptake).isWithin(0.02).of(116.74)
        assertThat(isf.lastValue.map { it.isfRatio }).isEqualTo(atWeightOne.map { it.isfRatio })

        // a higher recovery weight: every ISF ratio after the walk lower, the temp target's run still without one
        stubActivitySettings(1.0, 2.0)
        openAPSAutoISFPlugin.recomputeActivityHistory()
        verify(activityMultiplierHistory, times(3)).replace(basal.capture())
        verify(activityCurveHistory, times(3)).replace(isf.capture())
        for (k in runs.indices) assertThat(isf.lastValue[k].isfRatio).isAtMost(atWeightOne[k].isfRatio)
        assertThat(isf.lastValue[5].isfRatio).isLessThan(0.97)
        assertThat(isf.lastValue[29].isfRatio).isLessThan(0.97)
        assertThat(isf.lastValue[28].isfRatio).isEqualTo(1.0)
        // both weights at 0: the curve gives nothing, and what the monitor set beside it holds, inactivity's at the last
        // run, where the pools have long been empty
        stubActivitySettings(0.0, 0.0)
        openAPSAutoISFPlugin.recomputeActivityHistory()
        verify(activityMultiplierHistory, times(4)).replace(basal.capture())
        verify(activityCurveHistory, times(4)).replace(isf.capture())
        verify(activityEffortHistory, times(4)).replace(effort.capture())
        assertThat(basal.lastValue.map { it.second }).isEqualTo(List(29) { 1.0 } + 1.3)
        assertThat(isf.lastValue.map { it.isfRatio }).isEqualTo(List(29) { 1.0 } + 1.3)
        assertThat(effort.lastValue.map { it.uptake }.distinct()).containsExactly(0.0)
        assertThat(recalculations).hasSize(4)
    }

    @Test
    fun theRatiosAreWorkedOutAgainWhenAWeightOrTheFloorChanges() {
        stubActivitySettings(1.0, 1.0)
        walkRuns(1_700_000_100_000L / 300_000L * 300_000L).forEach { openAPSAutoISFPlugin.activityCurveRuns.record(it) }
        openAPSAutoISFPlugin.onStart()
        // another setting: nothing to work out again
        rxBus.send(EventPreferenceChange(IntKey.ActivityMonitorIdleStart.key))
        verify(activityMultiplierHistory, never()).replace(any())
        // each of the three
        for (key in listOf(DoubleKey.ActivityFastWeight, DoubleKey.ActivityLateWeight, DoubleKey.InsulinTrafficJamCgmLag))
            rxBus.send(EventPreferenceChange(key.key))
        verify(activityMultiplierHistory, times(3)).replace(any())
        verify(activityCurveHistory, times(3)).replace(any())
        verify(activityEffortHistory, times(3)).replace(any())
        // no longer watched once the plugin stops
        openAPSAutoISFPlugin.onStop()
        rxBus.send(EventPreferenceChange(DoubleKey.InsulinTrafficJamCgmLag.key))
        verify(activityMultiplierHistory, times(3)).replace(any())
    }

    @Test
    fun aChangedWorkoutWorksThePoolsOutAgainFromTheRunBeforeIt() {
        stubActivitySettings(1.0, 1.0)
        StepService.clear()
        val min = 60_000L
        val t0 = 1_700_000_100_000L / 300_000L * 300_000L
        // a short workout early on, then a gym session marked from 40 to 100 minutes after t0 at intensity 1
        val early = ActivityWorkout(t0 + 5 * min, t0 + 15 * min, 1.0)
        val gym = ActivityWorkout(t0 + 40 * min, t0 + 100 * min, 1.0)
        // the loop's runs every 5 minutes for 3 hours, each bringing the pools up to the minute before its own
        fun runsWith(vararg workouts: ActivityWorkout): List<ActivityCurveRuns.Run> {
            val marked = workouts.map { ActivityCurve.Workout(StepService.minuteAt(it.start) until StepService.minuteAt(it.end), it.intensity) }
            var last = StepService.minuteAt(t0)
            var pools = ActivityCurve.State()
            return (1..36).map { k ->
                val time = t0 + k * 300_000L
                val (l, p) = ActivityCurve.advance(last, pools, StepService.minuteAt(time), emptyList(), 8.0, marked)
                last = l
                pools = p
                ActivityCurveRuns.Run(time, pools, 1.0, last)
            }
        }
        val recorded = runsWith(early, gym)
        recorded.forEach { openAPSAutoISFPlugin.activityCurveRuns.record(it) }
        val stateMinute = recorded.last().minute
        whenever(preferences.get(StringNonKey.ActivityCurveState)).thenReturn(ActivityCurve.encode(stateMinute, recorded.last().pools))
        val recalculations = ArrayList<Long>()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculations.add(it.oldDataTimestamp) }

        // left as it was, the runs come out as recorded, and there is nothing to work out again
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkouts(listOf(early, gym)).encode())
        openAPSAutoISFPlugin.reworkActivityFrom(gym.start)
        assertThat(openAPSAutoISFPlugin.activityCurveRuns.runs()).isEqualTo(recorded)
        verify(activityMultiplierHistory, never()).replace(any())
        assertThat(recalculations).isEmpty()

        // the session lasted 30 minutes, and was hard: from the last run before it on, the pools are worked out again with
        // it as it is now. The runs before it keep theirs, and what they hold carries on, even what could not be worked
        // out again: the early workout, no longer in the list, stands for steps the loop saw that are gone since.
        val hard = gym.copy(end = t0 + 70 * min, intensity = 1.6)
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkouts(listOf(hard)).encode())
        openAPSAutoISFPlugin.reworkActivityFrom(gym.start)
        val expected = runsWith(early, hard)
        val runs = openAPSAutoISFPlugin.activityCurveRuns.runs()
        assertThat(runs).isEqualTo(expected)
        assertThat(runs.take(8)).isEqualTo(recorded.take(8))                       // the curve up to minute 39
        for (k in 8 until runs.size) assertThat(runs[k]).isNotEqualTo(recorded[k])  // and from the session on
        assertThat(runs[11].pools.adrenaline).isGreaterThan(0.0)                     // the hard session's adrenaline
        assertThat(recorded[11].pools.adrenaline).isEqualTo(0.0)
        // the histories from the first run after the one it started from: the run at 40 minutes on, after the one at 35
        val basal = argumentCaptor<List<Pair<Long, Double>>>()
        val isf = argumentCaptor<List<ActivityCurveHistory.Entry>>()
        val effort = argumentCaptor<List<ActivityEffortHistory.Entry>>()
        verify(activityMultiplierHistory).replace(basal.capture())
        verify(activityCurveHistory).replace(isf.capture())
        verify(activityEffortHistory).replace(effort.capture())
        val settings = openAPSAutoISFPlugin.activitySettings()
        assertThat(basal.firstValue).isEqualTo(expected.drop(7).map { it.time to ActivityCurve.applied(it.pools, it.otherwise, settings) })
        assertThat(isf.firstValue.map { it.time }).isEqualTo(expected.drop(7).map { it.time })
        assertThat(effort.firstValue.map { it.uptake }).isEqualTo(expected.drop(7).map { ActivityCurve.appliedEffort(it.pools, it.otherwise, settings) })
        // the loop's next run takes the curve up from the new pools, and the insulin on board is worked out again
        verify(preferences).put(StringNonKey.ActivityCurveState, ActivityCurve.encode(stateMinute, expected.last().pools))
        assertThat(recalculations).containsExactly(t0 + 40 * min)
    }

    @Test
    fun aLoopRunWhileTheStepsAreReadKeepsItsStepsWhenTheCurveIsWorkedOutAgain() {
        stubActivitySettings(1.0, 1.0)
        StepService.clear()
        val min = 60_000L
        val t0 = 1_700_000_100_000L / 300_000L * 300_000L
        val m0 = StepService.minuteAt(t0)
        val workout = ActivityWorkout(t0 + 10 * min, t0 + 20 * min, 1.0)
        // the loop's runs every 5 minutes, each bringing the pools up to the minute before its own
        fun runsWith(steps: List<Pair<Long, Int>>, vararg workouts: ActivityWorkout): List<ActivityCurveRuns.Run> {
            val marked = workouts.map { ActivityCurve.Workout(StepService.minuteAt(it.start) until StepService.minuteAt(it.end), it.intensity) }
            var last = m0
            var pools = ActivityCurve.State()
            return (1..7).map { k ->
                val time = t0 + k * 300_000L
                val (l, p) = ActivityCurve.advance(last, pools, StepService.minuteAt(time), steps, 8.0, marked)
                last = l
                pools = p
                ActivityCurveRuns.Run(time, pools, 1.0, last)
            }
        }
        // six runs recorded before the workout was added, with no steps
        val before = runsWith(emptyList()).take(6)
        before.forEach { openAPSAutoISFPlugin.activityCurveRuns.record(it) }
        var state = ActivityCurve.encode(before.last().minute, before.last().pools)
        whenever(preferences.get(StringNonKey.ActivityCurveState)).thenAnswer { state }
        whenever(preferences.get(StringNonKey.ActivityWorkout)).thenReturn(ActivityWorkouts(listOf(workout)).encode())
        // while the rework reads the step counts in the database, the watch sends a walk of five minutes, and a loop run
        // brings the curve up to it and records its run
        val walk = (m0 + 30..m0 + 34).map { it to 100 }
        val expected = runsWith(walk, workout)
        whenever(persistenceLayer.getStepsCountFromTimeToTime(any(), any())).thenAnswer {
            StepService.recordWatchMinutes(m0 + 34, List(5) { 100 })
            openAPSAutoISFPlugin.activityCurveRuns.record(expected.last())
            state = ActivityCurve.encode(expected.last().minute, expected.last().pools)
            emptyList<SC>()
        }
        openAPSAutoISFPlugin.reworkActivityFrom(workout.start)
        // that run, and the curve the loop's next run takes up, keep the walk rather than five minutes without steps
        assertThat(openAPSAutoISFPlugin.activityCurveRuns.runs()).isEqualTo(expected)
        assertThat(expected.last().pools).isNotEqualTo(runsWith(emptyList(), workout).last().pools)
        verify(preferences).put(StringNonKey.ActivityCurveState, ActivityCurve.encode(expected.last().minute, expected.last().pools))
        StepService.clear()
    }

    @Test
    fun withNoRunsRecordedThereIsNothingToWorkOutAgain() {
        stubActivitySettings(1.0, 1.0)
        val recalculations = ArrayList<Long>()
        rxBus.toObservable(EventNewHistoryData::class.java).subscribe { recalculations.add(it.oldDataTimestamp) }
        openAPSAutoISFPlugin.recomputeActivityHistory()
        verify(activityMultiplierHistory, never()).replace(any())
        verify(activityCurveHistory, never()).replace(any())
        verify(activityEffortHistory, never()).replace(any())
        assertThat(recalculations).isEmpty()
    }

    @Test
    fun autoISFTest() {
        // TODO get profile
        val profile = profileFunction.getProfile(now) ?: return

        val oapsProfile = OapsProfileAutoIsf(
            dia = 0.0, // not used
            min_5m_carbimpact = 0.0, // not used
            max_iob = 10.0,
            max_daily_basal = 0.5,
            max_basal = 0.0,
            min_bg = 91.0,
            max_bg = 91.0,
            target_bg = 91.0,
            carb_ratio = 10.0,
            sens = 100.0,
            autosens_adjust_targets = false, // not used
            max_daily_safety_multiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier),
            current_basal_safety_multiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier),
            lgsThreshold = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsLgsThreshold)).toInt(),
            high_temptarget_raises_sensitivity = false,
            low_temptarget_lowers_sensitivity = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens), // was false,
            sensitivity_raises_target = preferences.get(BooleanKey.ApsSensitivityRaisesTarget),
            resistance_lowers_target = preferences.get(BooleanKey.ApsResistanceLowersTarget),
            adv_target_adjustments = SMBDefaults.adv_target_adjustments,
            exercise_mode = SMBDefaults.exercise_mode,
            half_basal_exercise_target = preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget),
            activity_detection = preferences.get(BooleanKey.ApsActivityDetection),
            recent_steps_5_minutes  = 5,
            recent_steps_10_minutes = 10,
            recent_steps_15_minutes = 15,
            recent_steps_30_minutes = 30,
            recent_steps_60_minutes = 60,
            phone_moved = false,
            time_since_start = 120,
            now = 15,
            maxCOB = SMBDefaults.maxCOB,
            skip_neutral_temps = false,
            remainingCarbsCap = SMBDefaults.remainingCarbsCap,
            enableUAM = false,
            A52_risk_enable = SMBDefaults.A52_risk_enable,
            SMBInterval = preferences.get(IntKey.ApsMaxSmbFrequency),
            enableSMB_with_COB = true,
            enableSMB_with_temptarget = true,
            allowSMB_with_high_temptarget = false,
            enableSMB_always = true,
            enableSMB_after_carbs = true,
            maxSMBBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb),
            maxUAMSMBBasalMinutes = preferences.get(IntKey.ApsUamMaxMinutesOfBasalToLimitSmb),
            bolus_increment = 0.1,
            carbsReqThreshold = preferences.get(IntKey.ApsCarbsRequestThreshold),
            current_basal = activePlugin.activePump.baseBasalRate,
            temptargetSet = true,
            autosens_max = preferences.get(DoubleKey.AutosensMax),
            out_units = "mg/dl",
            variable_sens = 47.11,
            autoISF_version = "3.2.0",
            enable_autoISF = false,
            autoISF_max = 1.5,
            autoISF_min = 0.7,
            bgAccel_ISF_weight = 0.0,
            bgBrake_ISF_weight = 0.0,
            pp_ISF_weight = 0.0,
            lower_ISFrange_weight = 0.0,
            higher_ISFrange_weight = 0.0,
            dura_ISF_weight = 0.0,
            smb_delivery_ratio = 0.5,
            smb_delivery_ratio_min = 0.6,
            smb_delivery_ratio_max = 1.0,
            smb_delivery_ratio_bg_range = 0.0,
            smb_max_range_extension = 1.0,
            enableSMB_EvenOn_OddOff_always = true,
            iob_threshold_percent = 100,
            profile_percentage = 100
        )
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11)                             // inactive
        whenever(oapsProfile.enable_autoISF).thenReturn(true)
        val glucoseStatus = glucoseStatusProvider.glucoseStatusData as GlucoseStatusAutoIsf
        whenever(glucoseStatus.corrSqu).thenReturn(0.4711)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11)                             // bad parabola
        whenever(preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens)).thenReturn(true)
        whenever(preferences.get(IntKey.ApsAutoIsfHalfBasalExerciseTarget)).thenReturn(160)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11 * 2.0)                       // exercise mode w/o AutoISF
        whenever(glucoseStatus.corrSqu).thenReturn(0.95)
        whenever(glucoseStatus.glucose).thenReturn(90.0)
        whenever(glucoseStatus.a0).thenReturn(90.3)
        whenever(glucoseStatus.a1).thenReturn(2.0)
        whenever(glucoseStatus.a2).thenReturn(3.0)
        whenever(glucoseStatus.bgAcceleration).thenReturn(2.0 * glucoseStatus.a2)
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(2.0)
        whenever(preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens)).thenReturn(true)
        whenever(preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget)).thenReturn(160.0)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11 * 2.0)                       // exercise mode w/o AutoISF
        whenever(glucoseStatus.corrSqu).thenReturn(0.95)
        whenever(glucoseStatus.glucose).thenReturn(90.0)
        whenever(glucoseStatus.a0).thenReturn(90.3)
        whenever(glucoseStatus.a1).thenReturn(2.0)
        whenever(glucoseStatus.a2).thenReturn(3.0)
        whenever(glucoseStatus.bgAcceleration).thenReturn(2.0 * glucoseStatus.a2)
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(2.0)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11 * 2.0 * 2.0)                 // acce_ISF + exercise mode
        whenever(preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens)).thenReturn(false)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11 * 2.0)                       // acce_ISF w/o exercise mode
        whenever(preferences.get(DoubleKey.ApsAutoIsfLowBgWeight)).thenReturn(2.0)
        assertThat(openAPSAutoISFPlugin.autoISF(profile)).isEqualTo(47.11 * 1.0)                       // bg_ISF strengthened by acce_ISF

    }
}
