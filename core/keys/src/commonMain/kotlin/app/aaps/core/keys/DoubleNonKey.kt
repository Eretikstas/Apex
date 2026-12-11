package app.aaps.core.keys

import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey

enum class DoubleNonKey(
    override val key: String,
    override val defaultValue: Double,
) : DoubleNonPreferenceKey {

    /** Our addition (docs/OUR_CHANGES.md): the last multiplier of the live AIMI basal learner, read by AutoISF. */
    LearnerAimiBasalMultiplier("learner_aimi_basal_multiplier", 1.0),

    /** Our addition (docs/OUR_CHANGES.md): the last dynamic CR strength written by AutoISF (CR in use = profile CR / this). */
    DynamicCrFactor("dynamic_cr_factor", 1.0),
}