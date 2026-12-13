package app.aaps.core.interfaces.aps

import kotlinx.serialization.Serializable

@Serializable
data class OapsProfileAutoIsf(
    var dia: Double, // AMA only
    var min_5m_carbimpact: Double, // AMA only
    var max_iob: Double,
    var max_daily_basal: Double,
    var max_basal: Double,
    var min_bg: Double,
    var max_bg: Double,
    var target_bg: Double,
    var carb_ratio: Double,
    var sens: Double,
    var autosens_adjust_targets: Boolean, // AMA only
    var max_daily_safety_multiplier: Double,
    var current_basal_safety_multiplier: Double,
    var high_temptarget_raises_sensitivity: Boolean,
    var low_temptarget_lowers_sensitivity: Boolean,
    var sensitivity_raises_target: Boolean,
    var resistance_lowers_target: Boolean,
    var adv_target_adjustments: Boolean,
    var exercise_mode: Boolean,
    var half_basal_exercise_target: Int,
    // Activity monitor
    val activity_detection: Boolean? = false,
    val recent_steps_5_minutes: Int? = 0,
    val recent_steps_10_minutes: Int? = 0,
    val recent_steps_15_minutes: Int? = 0,
    val recent_steps_30_minutes: Int? = 0,
    val recent_steps_60_minutes: Int? = 0,
    val phone_moved: Boolean? = false,
    val time_since_start: Long? = 0,
    val now: Int? = 0,
    // Activity monitor end
    var maxCOB: Int,
    var skip_neutral_temps: Boolean,
    var remainingCarbsCap: Int,
    var enableUAM: Boolean,
    var A52_risk_enable: Boolean,
    var SMBInterval: Int,
    var enableSMB_with_COB: Boolean,
    var enableSMB_with_temptarget: Boolean,
    var allowSMB_with_high_temptarget: Boolean,
    var enableSMB_always: Boolean,
    var enableSMB_after_carbs: Boolean,
    var maxSMBBasalMinutes: Int,
    var maxUAMSMBBasalMinutes: Int,
    var bolus_increment: Double,
    var carbsReqThreshold: Int,
    var current_basal: Double,
    var temptargetSet: Boolean,
    var autosens_max: Double,
    var out_units: String,
    var lgsThreshold: Int?,
    //AutoISF only
    var variable_sens: Double,
    var autoISF_version: String,
    var enable_autoISF: Boolean,
    var autoISF_max: Double,
    var autoISF_min: Double,
    var bgAccel_ISF_weight: Double,
    var bgBrake_ISF_weight: Double,
    var pp_ISF_weight: Double,
    var lower_ISFrange_weight: Double,
    var higher_ISFrange_weight: Double,
    var dura_ISF_weight: Double,
    var smb_delivery_ratio: Double,
    var smb_delivery_ratio_min: Double,
    var smb_delivery_ratio_max: Double,
    var smb_delivery_ratio_bg_range: Double,
    var smb_max_range_extension: Double,
    var enableSMB_EvenOn_OddOff_always: Boolean,
    var iob_threshold_percent: Int,
    var profile_percentage: Int,
    /** Our addition (docs/OUR_CHANGES.md): the multiplier of the live AIMI basal learner, 1.0 when it is off. */
    var aimi_basal_multiplier: Double = 1.0,
    /** Our addition (docs/OUR_CHANGES.md): a fast rise cuts the SMB under 5.0 mmol/L instead of stopping it. */
    var soft_max_delta: Boolean = false,
    /** Our addition (docs/OUR_CHANGES.md): AIMI night growth support (NGR) is on. */
    var night_growth: Boolean = false,
    /** Our addition: NGR age in years (AIMI default 14). */
    var night_growth_age: Int = 14,
    /** Our addition: NGR night window, hours of the day (AIMI default 22-06). */
    var night_growth_start_h: Int = 22,
    var night_growth_end_h: Int = 6,
    /** Our addition: extra max IOB NGR may add per 30 min, U. */
    var night_growth_max_iob_extra: Double = 0.5,
    /** Our addition: DIA of the insulin in force, hours (the NGR learner uses it). */
    var night_growth_dia_h: Double = 5.0,
    var cycleEvidence: AutoIsfCycle? = null
)