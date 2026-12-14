package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.configuration.Constants

/**
 * Glucose text for the AIMI decision log (the reason shown in the app and in Nightscout), in the
 * units the person uses. AIMI computes in mg/dL; only the text changes here.
 *
 * `DetermineBasalAIMI2` sets [mmol] at the start of every tick from the profile units. The default
 * is mg/dL, so tests and replays that never set it keep their old text.
 */
internal object AimiBgText {

    /** True when the person uses mmol/L. */
    var mmol: Boolean = false

    /** A glucose value given in mg/dL: "8.4" in mmol/L, "151" in mg/dL. */
    fun bg(mgdl: Double): String = if (mmol) aimiFmt1(mgdl * Constants.MGDL_TO_MMOLL) else aimiFmt0(mgdl)

    fun bg(mgdl: Float): String = bg(mgdl.toDouble())

    fun bg(mgdl: Int): String = bg(mgdl.toDouble())

    /**
     * A glucose change given in mg/dL (a delta, a rate or an ISF in mg/dL per U). Small numbers,
     * so mmol/L gets two decimals.
     */
    fun change(mgdl: Double): String = if (mmol) aimiFmt2(mgdl * Constants.MGDL_TO_MMOLL) else aimiFmt1(mgdl)

    fun change(mgdl: Float): String = change(mgdl.toDouble())

    /** An ISF given in mg/dL per U: "2.6" in mmol/L, "46" in mg/dL. */
    fun isf(mgdl: Double): String = if (mmol) aimiFmt1(mgdl * Constants.MGDL_TO_MMOLL) else aimiFmt0(mgdl)
}
