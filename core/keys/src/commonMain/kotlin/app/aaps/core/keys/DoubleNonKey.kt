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
}