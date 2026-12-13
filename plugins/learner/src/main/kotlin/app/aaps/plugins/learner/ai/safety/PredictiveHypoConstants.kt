package app.aaps.plugins.learner.ai.safety

/** Copied from AIMI `PredictiveHypoEvaluator`: the numbers the auditor profile gate uses. */
object PredictiveHypoConstants {
    const val TOLERANCE_MGDL = 5.0
    const val RISING_FAST_DELTA = 4.0
    const val RISING_MODERATE_DELTA = 2.0
    const val FAST_FALL_DELTA = -2.0
    const val DEFAULT_HYPER_ARTIFACT_MARGIN_MGDL = 40.0
}
