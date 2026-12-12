package app.aaps.plugins.aps.openAPSAutoISF.guard

import kotlin.math.max
import kotlin.math.min

/**
 * Our addition (docs/OUR_CHANGES.md, user 12.12): how our extra modules work together, so that they never pull in
 * opposite directions in the same loop run.
 *
 * Boosts (more insulin): night growth support (NGR: basal, SMB, max IOB) and the live AIMI basal learner above 1.0.
 * Protections (less insulin): calm after a low or a meal, stacking brake, basal stop at a large IOB.
 *
 * Rules:
 * 1. Protection first: while a protection acts, every boost is off for this run. After a low under 70 mg/dL in the
 *    last [RECENT_LOW_MIN] minutes the boosts are off too, also when the calm switch is off.
 * 2. One ceiling for the basal: the boosts together never take the basal above [MAX_BOOSTED_BASAL] x the profile basal.
 *    Autosens itself is not cut by this (the basal from autosens alone stays as stock AutoISF computes it).
 *
 * Stock AutoISF stays as it is, except where a protection switch the user turned on says otherwise.
 */
object BoostPolicy {

    const val RECENT_LOW_MIN = 45L
    const val MAX_BOOSTED_BASAL = 1.3

    enum class Block { NONE, RECENT_LOW, CALM, BASAL_STOP, STACKING }

    /** Why the boosts are off in this run, or [Block.NONE] when they may act. */
    fun block(input: AutoIsfGuardInput, calm: CalmReason, basalStop: Boolean, stacking: Boolean = false): Block = when {
        calm != CalmReason.NONE                                                                        -> Block.CALM
        input.minutesSinceLow != null && input.minutesSinceLow in 0..RECENT_LOW_MIN                    -> Block.RECENT_LOW
        basalStop                                                                                      -> Block.BASAL_STOP
        stacking                                                                                       -> Block.STACKING
        else                                                                                           -> Block.NONE
    }

    /**
     * The basal after the boosts, held at the ceiling. [autosensBasal] is profile basal x autosens (not cut);
     * [profileBasal] the basal of the profile now. Never returns more than [basal].
     */
    fun capBasal(basal: Double, profileBasal: Double, autosensBasal: Double): Double {
        if (!basal.isFinite() || !profileBasal.isFinite() || profileBasal <= 0.0) return basal
        val ceiling = max(autosensBasal.takeIf { it.isFinite() } ?: profileBasal, profileBasal * MAX_BOOSTED_BASAL)
        return min(basal, ceiling)
    }

    fun text(block: Block): String = when (block) {
        Block.NONE       -> ""
        Block.RECENT_LOW -> "low in the last $RECENT_LOW_MIN min"
        Block.CALM       -> "calm"
        Block.BASAL_STOP -> "basal stop"
        Block.STACKING   -> "stacking brake"
    }
}
