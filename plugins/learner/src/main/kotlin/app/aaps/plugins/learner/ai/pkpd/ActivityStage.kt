package app.aaps.plugins.learner.ai.pkpd

/** The stage of insulin action (copied from AIMI `InsulinActionState`). */
enum class ActivityStage {
    RISING,    // onset to peak
    PEAK,      // near the peak
    FALLING,   // after the peak
    TAIL       // long low tail
}
