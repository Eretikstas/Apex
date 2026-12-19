package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.OapsProfileAimi

/** Lowest ratio AAPS core may be given. Same bounds as the ratio clamp in `DecideT3cBypass`. */
internal const val AAPS_RATIO_MIN: Double = 0.25

/** Highest ratio AAPS core may be given. Same bounds as the ratio clamp in `DecideT3cBypass`. */
internal const val AAPS_RATIO_MAX: Double = 4.0

/**
 * AIMI and AAPS core read the sensitivity ratio in opposite ways.
 *
 * AIMI builds its own ratio as `tdd2Days / tdd24Hrs`, so for AIMI a value **below 1 means
 * resistant**: more insulin was used today than in the two-day average. Every AIMI file uses it
 * that way, and so do the AIMI log lines.
 *
 * AAPS core uses the oref1 meaning. [AutosensResult.ratioFromTdd] is documented there as
 * "insulin within last24h/average7days", so for core a value **above 1 means resistant**. Core
 * scales the reference basal rate by that value when it works out the insulin on board from
 * temporary basals, in `app.aaps.core.objects.extensions.iobCalc`.
 *
 * Giving core the AIMI value unchanged makes the insulin on board wrong in both directions: too
 * low when AIMI sees sensitivity, too high when it sees resistance. Convert at the boundary and
 * leave every AIMI-side use alone, because those already match the AIMI meaning.
 *
 * The result is kept inside [AAPS_RATIO_MIN] and [AAPS_RATIO_MAX] so that one odd TDD reading
 * cannot scale the basal rate without limit. A value that cannot be used gives 1.0, which is
 * neutral and changes nothing.
 */
internal fun aimiRatioToAapsRatio(aimiRatio: Double): Double {
    if (!aimiRatio.isFinite() || aimiRatio <= 0.0) return 1.0
    return (1.0 / aimiRatio).coerceIn(AAPS_RATIO_MIN, AAPS_RATIO_MAX)
}

/**
 * A ratio written in the AAPS core meaning, read back in the AIMI meaning.
 *
 * Use it for a number that core measured, such as the deviation based autosens, before any AIMI
 * file reads it. See [aimiRatioToAapsRatio] for the two meanings; this is the way back.
 *
 * A value that cannot be used gives 1.0, which is neutral and changes nothing.
 */
internal fun aapsRatioToAimiRatio(aapsRatio: Double): Double {
    if (!aapsRatio.isFinite() || aapsRatio <= 0.0) return 1.0
    return (1.0 / aapsRatio).coerceIn(AAPS_RATIO_MIN, AAPS_RATIO_MAX)
}

/**
 * The same [AutosensResult] with its ratios written in the AAPS core meaning. Use it for every
 * value handed to core or shown outside AIMI. See [aimiRatioToAapsRatio] for why.
 *
 * [AutosensResult.ratioFromCarbs] is left alone: AIMI always writes 1.0 there.
 */
internal fun AutosensResult.toAapsConvention(): AutosensResult =
    copy(
        ratio = aimiRatioToAapsRatio(ratio),
        ratioFromTdd = aimiRatioToAapsRatio(ratioFromTdd),
    )

/**
 * The one sensitivity every dosing step must read, in the AIMI meaning: above 1 means sensitive.
 *
 * It is [OapsProfileAimi.measured_sensitivity_ratio], the deviation based autosens of AAPS core,
 * already converted by [aapsRatioToAimiRatio] in `OpenAPSAIMIPlugin`. Core keeps it between the
 * autosens min and max preferences, so it is bounded.
 *
 * Do **not** read `AimiTickContext.autosensData.ratio` in a new dosing step. That one is built as
 * `tdd2Days / tdd24Hrs`, so it says how much insulin was delivered, not how the person reacts to
 * insulin. Its numerator is held up by the TDD7 preference and its denominator empties overnight,
 * so it climbs hour by hour until the morning and has no bound of its own.
 *
 * The basal, the working target, the PkPd prediction ISF, the T3c prediction ISF and the
 * trajectory ISF read this function. Three places still read the old ratio on purpose, and each
 * one needs its own decision before it can move:
 *  - `DecideSignalPrepPkpd`, which carries it to the Drift Terminator trigger in
 *    `DecidePostHypoDrift`. **That is a dose path**: the trigger is `target + 10, 15 or 30 mg/dL`
 *    by the ratio, and a value near 1.0 would make the terminator fire on a smaller excursion.
 *    It also feeds `NightGrowthResistanceLearner` and the ML tick.
 *  - `applyBasalFirstPolicy` in `DetermineBasalAIMI2`, which compares against 0.8. Neither ratio
 *    reaches 0.8 on a bounded profile, so the branch is dead either way.
 *  - the decision JSON export, which only describes the tick.
 *
 * `null` means core has no reading yet, or the autosens mode is off. 1.0 is then neutral and
 * changes nothing, the same way core holds its own ratio at 1.0 until it has enough data. A value
 * that is not finite or not above zero is read the same way: every reader multiplies or divides by
 * it, so a zero would wipe out the sensitivity instead of leaving it alone.
 */
internal fun OapsProfileAimi.measuredSensitivityOrNeutral(): Double =
    measured_sensitivity_ratio?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
