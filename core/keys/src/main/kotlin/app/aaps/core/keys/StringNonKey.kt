package app.aaps.core.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

enum class StringNonKey(
    override val key: String,
    override val defaultValue: String,
    override val exportable: Boolean = true
) : StringNonPreferenceKey {

    QuickWizard(key = "QuickWizard", defaultValue = "[]"),
    WearCwfWatchfaceName(key = "wear_cwf_watchface_name", defaultValue = ""),
    WearCwfAuthorVersion(key = "wear_cwf_author_version", defaultValue = ""),
    WearCwfFileName(key = "wear_cwf_filename", defaultValue = ""),
    BolusInfoStorage(key = "key_bolus_storage", defaultValue = ""),
    ActivePumpType(key = "active_pump_type", defaultValue = ""),
    ActivePumpSerialNumber(key = "active_pump_serial_number", defaultValue = ""),
    SmsOtpSecret("smscommunicator_otp_secret", defaultValue = ""),
    TotalBaseBasal("TBB", defaultValue = "10.00"),
    ActivityMultiplierHistory("activity_multiplier_history", defaultValue = "", exportable = false),
    /** The AutoISF activity curve's pools and the minute of steps they are updated through (ActivityCurve.encode). */
    ActivityCurveState("activity_curve_minutes", defaultValue = "", exportable = false),
    /** The ISF ratio the activity monitor applied over the last two days, for the overview's Physical activity graph (ActivityCurveHistory). */
    ActivityCurveHistory("activity_curve_history", defaultValue = "", exportable = false),
    /** What the activity curve gave the loop runs of the last two days, to work their ratios out again when its settings change (ActivityCurveRuns). */
    ActivityCurveRuns("activity_curve_runs", defaultValue = "", exportable = false),
    /** The working muscle's uptake the loop counted as insulin activity over the last two days (ActivityEffortHistory). */
    ActivityEffortHistory("activity_effort_history", defaultValue = "", exportable = false),
    /** The last workout marked by hand for the activity curve (ActivityWorkout.encode), or empty. */
    ActivityWorkout("activity_workout", defaultValue = "", exportable = false),
    /** The sick days of the last two days and the one running (SickDays.encode), or empty. */
    SickDays("sick_days", defaultValue = "", exportable = false)
}
