package app.aaps.plugins.aps.openAPSAutoISF.guard

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Our addition (docs/OUR_CHANGES.md): protections taken from AIMI (dev_OAPSAIMI, user 11.12/12.12).
 * Each one can only give LESS insulin, and each has its own switch (all off by default).
 *
 * 1. Calm after a low (AIMI `AimiPostHypoClassifier` + `PostHypoDeliveryAuthority` + `PostHypoProjectionCap`):
 *    for [AFTER_LOW_MIN] minutes after a reading under [LOW_MGDL]: no SMB, the AutoISF factors do not make the ISF
 *    stronger, and the prediction used for the temp basal is capped.
 * 2. Calm after a meal (user 12.12, "the same as after a low"): the same rules for [AutoIsfGuardInput.afterMealMinutes]
 *    minutes after a carb entry of [MEAL_CARBS_G] g or more. Hypo carbs (4-6 g) stay under that limit.
 *    Both end early on a strong rise: glucose at least target + 30 mg/dL and more than 15 mg/dL in 5 min
 *    (AIMI `PostHypoAggressiveRiseExit`).
 * 3. Stacking brake (AIMI `InsulinStackingStance`): a lot of insulin on board, glucose no longer rising, and the
 *    prediction is going down: the SMB is cut to x0.32, not more than 0.38 U.
 * 4. Basal stop at a large IOB (AIMI `DynamicBasalStackCap`): when IOB x ISF can bring glucose under 70 mg/dL by
 *    itself, the temp basal is not raised above the profile basal. Not during a meal (carbs in the last 3 h).
 */
data class AutoIsfGuardInput(
    val afterLowOn: Boolean = false,
    val afterMealOn: Boolean = false,
    val stackingBrakeOn: Boolean = false,
    val basalStackCapOn: Boolean = false,
    /** Minutes since the last reading under [AimiGuards.LOW_MGDL], null when none in the last hour. */
    val minutesSinceLow: Long? = null,
    /** Minutes since the last carb entry of [AimiGuards.MEAL_CARBS_G] g or more, null when none. */
    val minutesSinceMeal: Long? = null,
    /** How long the calm after a meal lasts. */
    val afterMealMinutes: Int = AimiGuards.AFTER_LOW_MIN.toInt(),
    /** Carbs of any size entered in the last 3 hours (a meal: no basal stop). */
    val carbsLast3h: Boolean = false,
)

enum class CalmReason { NONE, AFTER_LOW, AFTER_MEAL }

object AimiGuards {

    const val LOW_MGDL = 70.0
    const val AFTER_LOW_MIN = 45L
    const val MEAL_CARBS_G = 15.0

    /** Strong rise exit (AIMI `PostHypoAggressiveRiseExit`). */
    const val EXIT_TARGET_MARGIN_MGDL = 30.0
    const val EXIT_DELTA_MGDL = 15.0
    const val MEAL_EXIT_DELTA_MGDL = 9.0
    const val MEAL_EXIT_BG_MGDL = 162.0

    /** Prediction cap (AIMI `PostHypoProjectionCap`): target + 30 + 15 mg/dL, and a rise budget of 25..60 mg/dL. */
    const val CAP_TARGET_MARGIN_MGDL = 45.0

    const val STACK_SMB_FACTOR = 0.32
    const val STACK_SMB_MAX_U = 0.38

    /** Which calm rule is on now, or NONE. */
    fun calm(input: AutoIsfGuardInput, bg: Double, targetBg: Double, delta: Double): CalmReason {
        val reason = when {
            input.afterLowOn && input.minutesSinceLow != null && input.minutesSinceLow in 0..AFTER_LOW_MIN -> CalmReason.AFTER_LOW
            input.afterMealOn && input.minutesSinceMeal != null && input.minutesSinceMeal in 0..input.afterMealMinutes.toLong() -> CalmReason.AFTER_MEAL
            else -> CalmReason.NONE
        }
        if (reason == CalmReason.NONE) return reason
        if (strongRise(bg, targetBg, delta)) return CalmReason.NONE
        if (reason == CalmReason.AFTER_MEAL && mealRise(bg, targetBg, delta)) return CalmReason.NONE
        return reason
    }

    /**
     * The softer exit, only for the calm after a meal (user 13.12): glucose [EXIT_TARGET_MARGIN_MGDL] over the target and
     * rising more than [MEAL_EXIT_DELTA_MGDL] (0.5 mmol/L) in 5 minutes, or glucose [MEAL_EXIT_BG_MGDL] (9.0 mmol/L) or
     * more and rising at all. The calm after a low keeps only the strong exit. On 60 days of history this ended the
     * meal calm earlier or at all after 20 of 84 meals of 15 g or more; 6 of them went under 3.9 later in reality
     * (all meals: 38 of 84).
     */
    fun mealRise(bg: Double, targetBg: Double, delta: Double): Boolean =
        bg.isFinite() && targetBg > 0.0 && delta.isFinite() && (
            (bg >= targetBg + EXIT_TARGET_MARGIN_MGDL && delta > MEAL_EXIT_DELTA_MGDL) ||
                (bg >= MEAL_EXIT_BG_MGDL && delta > 0.0)
            )

    fun strongRise(bg: Double, targetBg: Double, delta: Double): Boolean =
        bg.isFinite() && targetBg > 0.0 && delta.isFinite() &&
            bg >= targetBg + EXIT_TARGET_MARGIN_MGDL && delta > EXIT_DELTA_MGDL

    /**
     * The prediction the temp basal works from, capped while a calm rule is on. Returns [prediction] unchanged
     * when the cap would be under glucose + 5 (glucose is already above the band: no cap).
     */
    fun capPrediction(prediction: Double, bg: Double, targetBg: Double, delta: Double): Double {
        if (!prediction.isFinite()) return prediction
        val budget = max(25.0, delta * 12.0).coerceAtMost(60.0)
        val ceiling = min(bg + budget, targetBg + CAP_TARGET_MARGIN_MGDL)
        val floor = bg + 5.0
        if (ceiling < floor) return prediction
        return min(prediction, ceiling)
    }

    /** IOB from which the stacking brake starts watching. */
    fun stackingIobFloor(maxIob: Double): Double = max(1.0, max(maxIob, 0.5) * 0.26)

    /**
     * True when the stacking brake applies (AIMI `InsulinStackingStance`, without the AIMI meal phases:
     * COB with a clear rise counts as a meal that still absorbs).
     */
    @Suppress("LongParameterList")
    fun stacking(
        input: AutoIsfGuardInput,
        bg: Double,
        delta: Double,
        shortAvgDelta: Double,
        targetBg: Double,
        iob: Double,
        maxIob: Double,
        eventualBg: Double,
        minPredBg: Double,
        cob: Double,
    ): Boolean {
        if (!input.stackingBrakeOn || !bg.isFinite() || !targetBg.isFinite()) return false
        val meal = cob > 0.0
        if (meal && (delta >= 2.0 || shortAvgDelta >= 2.5)) return false
        if (max(iob, 0.0) < stackingIobFloor(maxIob)) return false
        if (delta >= 4.5 || shortAvgDelta >= 4.5) return false
        if (delta >= 3.2 && shortAvgDelta >= 3.0 && bg < targetBg + 95) return false
        if (bg > targetBg + 85 && (delta > 0.8 || shortAvgDelta > 1.2)) return false
        val cautionBand = bg in 70.0..130.0 && !meal
        if (bg < targetBg + 18 && !cautionBand) return false
        if (delta > 2.25 || shortAvgDelta > 4.0) return false
        // An eventual BG far above glucose is an artefact for this check (AIMI sanitize rule).
        val ev = eventualBg.takeIf { it.isFinite() && !(it > 300.0 && it > bg + 80.0) }
        val mn = minPredBg.takeIf { it.isFinite() }
        return (ev != null && ev < bg - 6.0) || (mn != null && mn < bg - 10.0)
    }

    /** The SMB after the stacking brake. */
    fun brakeSmb(microBolus: Double, bolusIncrement: Double): Double {
        val cut = min(microBolus * STACK_SMB_FACTOR, STACK_SMB_MAX_U)
        if (bolusIncrement <= 0.0) return cut
        val steps = 1.0 / bolusIncrement
        return floor(cut * steps) / steps
    }

    /** True when the temp basal must not go above the profile basal (AIMI `DynamicBasalStackCap`). */
    fun basalStackCap(input: AutoIsfGuardInput, bg: Double, iob: Double, sens: Double): Boolean {
        if (!input.basalStackCapOn || input.carbsLast3h) return false
        if (!bg.isFinite() || !sens.isFinite() || sens <= 0.0 || !iob.isFinite()) return false
        return max(iob, 0.0) * sens >= bg - LOW_MGDL
    }
}
