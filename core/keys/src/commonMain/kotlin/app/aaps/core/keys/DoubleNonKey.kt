package app.aaps.core.keys

import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey

enum class DoubleNonKey(
    override val key: String,
    override val defaultValue: Double,
) : DoubleNonPreferenceKey {

    /** Our addition (docs/OUR_CHANGES.md): the last multiplier of the live AIMI basal learner, read by AutoISF. */
    LearnerAimiBasalMultiplier("learner_aimi_basal_multiplier", 1.0),

    /** Our addition (docs/OUR_CHANGES.md): the dynamic CR multiplier AutoISF used last (CR in use = profile CR x this). */
    DynamicCrMultiplier("dynamic_cr_multiplier", 1.0),

    /** Our addition: the multiplier the learner gives for now, also when the dynamic CR switch is off (overview). */
    DynamicCrPreview("dynamic_cr_preview", 1.0),

    /**
     * Our addition: the AI auditor's answer for the next AutoISF run (written by the learner, time in
     * `LongNonKey.LearnerAuditorAt`). SMB and temp basal factors are 1.0 or lower; AutoISF only lowers with them.
     */
    LearnerAuditorSmbFactor("learner_auditor_smb_factor", 1.0),
    LearnerAuditorTbrFactor("learner_auditor_tbr_factor", 1.0),

    /** Our addition: the ISF factor the auditor's profile check allows now (0.85-1.15), time in `LongNonKey.LearnerAuditorIsfAt`. */
    LearnerAuditorIsfFactor("learner_auditor_isf_factor", 1.0),
}