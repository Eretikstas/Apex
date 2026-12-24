package app.aaps.plugins.aps.openAPSAIMI.pkpd

/**
 * Logique de throttle intelligent SMB vs TBR basé sur l'état de l'action insulinique.
 * 
 * Principe: Ajuster la cadence et l'amplitude des SMBs selon le stage d'activité
 * de l'insuline active, tout en privilégiant TBR quand approprié.
 * 
 * GARANTIE: Jamais de blocage total. smbFactor minimum = 0.2
 */
object SmbTbrThrottleLogic {

    /** How far above target, in mg/dL, counts as a high BG for rule 1. */
    const val HIGH_BG_OVERRIDE_MGDL = 60.0

    /** Share of insulin activity from which rule 1 keeps the low factor, as in the "near peak" rule. */
    const val PEAK_ACTIVITY_SHARE = 0.7

    /**
     * Calcule le throttle approprié basé sur l'état insulinique et la tendance BG
     */
    fun computeThrottle(
        actionState: InsulinActionState,
        bgDelta: Double,
        bgRising: Boolean,
        targetBg: Double,
        currentBg: Double
    ): SmbTbrThrottle {
        
        // Rule 1: BG well above target. This rule is FIRST on purpose.
        //
        // It used to be last, after the "onset unconfirmed" and "near peak" rules, so it could never
        // run: a high BG almost always matches one of those two first. Measured on the 2026-12-13..19
        // logs: all 479 throttle decisions came from the "onset unconfirmed" rule and this one fired
        // zero times, also in the 108 loops with BG above 13 mmol/L and rising. The whole chain then
        // left about 10% of what the UAM model asked (maintainer, 2026-12-19).
        //
        // At the peak of insulin action the stacking risk is highest, so the factor stays at the 0.6
        // of the "onset unconfirmed" rule there. That is what those loops already got, because that
        // rule ran first, so this change never lowers a dose. Above the peak the factor is 0.9.
        //
        // Both branches keep preferTbr on, as the rule they replace did. It raises the temp basal by
        // 15% through `pkpdPreferTbrBoost`, and that is what makes the loop send a temp basal command
        // every tick. The pump is only read when a command is sent: of 160 fresh status reads on
        // 2026-12-19, 153 came within two minutes of one. With preferTbr off the requested rate
        // stopped changing, no command went out, and the status went 34 minutes old, past the 30
        // minute "pump unreachable" alarm. Three earlier nights in the same hours never passed
        // 7.3 minutes. Keeping the pump awake through a dose boost is a side effect, not a design:
        // the driver should read the status on a timer of its own.
        if (currentBg > targetBg + HIGH_BG_OVERRIDE_MGDL) {
            val atPeak = actionState.activityStage == ActivityStage.PEAK ||
                actionState.activityNow > PEAK_ACTIVITY_SHARE
            return if (atPeak) {
                SmbTbrThrottle(
                    smbFactor = 0.6,
                    intervalAddMin = 3,
                    preferTbr = true,
                    reason = "High BG at insulin peak → SMB kept low"
                )
            } else {
                SmbTbrThrottle(
                    smbFactor = 0.9,
                    intervalAddMin = 0,
                    preferTbr = true,
                    reason = "High BG override → SMB permitted"
                )
            }
        }

        // Règle 2: Onset non confirmé + BG monte → TBR prioritaire, SMB réduit
        // Rationale: On ne sait pas encore si l'insuline agit vraiment
        if (!actionState.onsetConfirmed && bgRising) {
            return SmbTbrThrottle(
                smbFactor = 0.6,
                intervalAddMin = 3,
                preferTbr = true,
                reason = "Onset unconfirmed, rising BG → TBR priority"
            )
        }
        
        // Règle 3: Near peak (activité élevée) → SMB très réduit
        // Rationale: Risque de stacking maximal quand l'insuline est la plus active
        if (actionState.activityStage == ActivityStage.PEAK || actionState.activityNow > 0.7) {
            return SmbTbrThrottle(
                smbFactor = 0.3,
                intervalAddMin = 5,
                preferTbr = true,
                reason = "Near peak / High activity → SMB throttled"
            )
        }
        
        // Rule 3b: the rules below raise the SMB (0.7 falling, 1.0 tail, 1.0 by default), and they
        // ask for an onset the glucose itself confirmed. An onset confirmed only because the dose is
        // older than the insulin peak is a timing estimate, not proof that the insulin is working,
        // and on a small profile basal it is confirmed on nearly every tick with insulin on board.
        // Without this rule such a tick jumps from the cautious 0.6 of rule 2 to 1.0 while glucose
        // is still climbing. It also keeps a flat or falling glucose from taking more than a rising
        // one, which the default below did.
        if (!actionState.onsetFromMeasurement) {
            return SmbTbrThrottle(
                smbFactor = 0.6,
                intervalAddMin = 3,
                preferTbr = true,
                reason = "Onset not measured → SMB kept low"
            )
        }

        // Règle 4: Tail (résiduel faible) + BG monte → SMB permissif
        // Rationale: Fin d'action, peu de risque d'empilement
        if (actionState.activityStage == ActivityStage.TAIL && 
            actionState.residualEffect < 0.3 && 
            bgRising) {
            return SmbTbrThrottle(
                smbFactor = 1.0,
                intervalAddMin = 0,
                preferTbr = false,
                reason = "Tail stage, low residual → SMB permitted"
            )
        }
        
        // Règle 5: Falling (post-peak normal) → SMB modéré
        // Rationale: Décroissance normale, prudence modérée
        if (actionState.activityStage == ActivityStage.FALLING) {
            return SmbTbrThrottle(
                smbFactor = 0.7,
                intervalAddMin = 2,
                preferTbr = false,
                reason = "Falling stage → SMB moderate"
            )
        }
        
        // Défaut: Normal (RISING avec onset confirmé)
        return SmbTbrThrottle.normal()
    }
}
