package app.aaps.plugins.aps.openAPSAutoISF

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAutoIsf
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever

/** determine_basal with the activity monitor's two ratios: the basal rate takes the basal ratio, the rest the ISF ratio. */
class DetermineBasalAutoISFTest : TestBaseWithProfile() {

    private lateinit var determineBasal: DetermineBasalAutoISF

    @BeforeEach fun prepare() {
        determineBasal = DetermineBasalAutoISF(profileUtil)
        determineBasal.preferences = preferences
    }

    /** A profile of 1 U/h at an ISF of 50 mg/dL/U and a target of 100 mg/dL, without SMBs or AutoISF's own changes. */
    private fun profile() = OapsProfileAutoIsf(
        dia = 0.0, min_5m_carbimpact = 0.0, max_iob = 5.0, max_daily_basal = 1.0, max_basal = 3.0,
        min_bg = 100.0, max_bg = 100.0, target_bg = 100.0, carb_ratio = 10.0, sens = 50.0, autosens_adjust_targets = false,
        max_daily_safety_multiplier = 3.0, current_basal_safety_multiplier = 4.0, lgsThreshold = 65,
        high_temptarget_raises_sensitivity = false, low_temptarget_lowers_sensitivity = false, sensitivity_raises_target = false,
        resistance_lowers_target = false, adv_target_adjustments = false, exercise_mode = false, half_basal_exercise_target = 160.0,
        activity_detection = true, recent_steps_5_minutes = 0, recent_steps_10_minutes = 0, recent_steps_15_minutes = 0,
        recent_steps_30_minutes = 0, recent_steps_60_minutes = 0, phone_moved = true, time_since_start = 120, now = 15,
        maxCOB = 120, skip_neutral_temps = false, remainingCarbsCap = 90, enableUAM = false, A52_risk_enable = false,
        SMBInterval = 3, enableSMB_with_COB = false, enableSMB_with_temptarget = false, allowSMB_with_high_temptarget = false,
        enableSMB_always = false, enableSMB_after_carbs = false, maxSMBBasalMinutes = 30, maxUAMSMBBasalMinutes = 30,
        bolus_increment = 0.1, carbsReqThreshold = 1, current_basal = 1.0, temptargetSet = false, autosens_max = 1.2,
        out_units = "mg/dl", variable_sens = 50.0, autoISF_version = "3.2.0", enable_autoISF = false, autoISF_max = 1.5,
        autoISF_min = 0.7, bgAccel_ISF_weight = 0.0, bgBrake_ISF_weight = 0.0, pp_ISF_weight = 0.0, lower_ISFrange_weight = 0.0,
        higher_ISFrange_weight = 0.0, dura_ISF_weight = 0.0, smb_delivery_ratio = 0.5, smb_delivery_ratio_min = 0.6,
        smb_delivery_ratio_max = 1.0, smb_delivery_ratio_bg_range = 0.0, smb_max_range_extension = 1.0,
        enableSMB_EvenOn_OddOff_always = false, iob_threshold_percent = 100, profile_percentage = 100
    )

    /** determine_basal's log for a steady 120 mg/dL, no insulin on board and [carbs] g eaten just now. */
    private fun log(basalRatio: Double, isfRatio: Double, carbs: Double): String {
        whenever(preferences.get(DoubleKey.ActivityMonitorRatio)).thenReturn(basalRatio)
        whenever(preferences.get(DoubleKey.ActivityMonitorIsfRatio)).thenReturn(isfRatio)
        whenever(preferences.get(BooleanKey.ActivityMonitorStepsActive)).thenReturn(basalRatio < 1.0 || isfRatio < 1.0)
        whenever(preferences.get(BooleanKey.ActivityMonitorStepsInactive)).thenReturn(false)
        val rt = determineBasal.determine_basal(
            glucose_status = GlucoseStatusAutoIsf(glucose = 120.0, date = now),
            currenttemp = CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0),
            iob_data_array = arrayOf(IobTotal(now, iobWithZeroTemp = IobTotal(now))),
            profile = profile(),
            autosens_data = AutosensResult(),
            meal_data = MealData(carbs = carbs, mealCOB = carbs, lastCarbTime = now),
            microBolusAllowed = false, currentTime = now, flatBGsDetected = false, autoIsfMode = false, loop_wanted_smb = "AAPS",
            smb_ratio = 0.5, smb_max_range_extension = 1.0, iob_th_effective = null, activity_consoleLog = "",
            auto_isf_consoleError = mutableListOf(), auto_isf_consoleLog = mutableListOf()
        )
        return rt.consoleError!!.joinToString(" ")
    }

    @Test
    fun duringActivityTheCarbsLeftAreSpreadByTheIsfRatioNotTheBasalRatio() {
        // after a walk: the basal rate at the floor 0.5, the ISF at the recovery's 0.86, and 20 g just eaten
        val log = log(basalRatio = 0.5, isfRatio = 0.86, carbs = 20.0)
        assertThat(log).contains("adjusting basal from 1.0 to 0.5;")
        assertThat(log).contains("ISF from 50.0 to 58.1")
        // the carbs not seen absorbing yet are expected over 3 h / 0.86 = 3.5 h, not over 3 h / 0.5 = 6 h: the muscle's
        // own uptake, which the basal ratio holds besides, does not make a meal absorb more slowly
        assertThat(log).contains("remainingCATime:3.5hours")
    }

    @Test
    fun withTheFloorAtOneTheBasalRateStaysWhileTheRestTakesTheIsfRatio() {
        val log = log(basalRatio = 1.0, isfRatio = 0.86, carbs = 20.0)
        assertThat(log).contains("Basal unchanged: 1.0;")
        assertThat(log).contains("ISF from 50.0 to 58.1")
        assertThat(log).contains("remainingCATime:3.5hours")
    }

    @Test
    fun withoutActivityTheCarbsLeftAreExpectedOverThreeHours() {
        val log = log(basalRatio = 1.0, isfRatio = 1.0, carbs = 20.0)
        assertThat(log).contains("Basal unchanged: 1.0;")
        assertThat(log).contains("remainingCATime:3.0hours")
    }
}
