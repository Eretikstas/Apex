package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Intensity
import app.aaps.plugins.aps.openAPSAIMI.model.LoopProfile

/**
 * Situation levers for the AIMI Context module.
 *
 * The existing [ContextInfluenceEngine] only moves SMB size, SMB interval and the
 * "prefer basal" flag. This file adds the other levers a situation can move, as PURE,
 * testable functions with hard child-safe limits:
 *  - isfFactor       : scales ISF. Above 1 = less insulin (safer). Below 1 = more insulin.
 *  - targetDeltaMgdl : shifts the target, at most +-9 mg/dL (= +-0.5 mmol/L).
 *  - crFactor        : scales "insulin for food". Below 1 = less insulin for the same carbs.
 *  - basalFactor     : scales basal. Below 1 = less basal (safe). Above 1 = more (illness only).
 *
 * These levers are NOT wired into the live insulin loop here. They are built and checked on
 * the bench first. Wiring them into the live decision changes real dosing and is a separate,
 * explicitly approved step (with a shadow period).
 *
 * Weight note: the only absolute amount, the per-SMB ceiling, is given PER KG of the live
 * weight setting, so it grows as the child grows. All the factors above are ratios, so they
 * already travel with growth through the base profile and do not depend on weight.
 */
data class SituationLevers(
    val isfFactor: Double,
    val targetDeltaMgdl: Double,
    val crFactor: Double,
    val basalFactor: Double,
) {
    init {
        require(isfFactor in ISF_MIN..ISF_MAX) {
            "isfFactor must be [$ISF_MIN, $ISF_MAX], got $isfFactor"
        }
        require(targetDeltaMgdl in TARGET_DELTA_MIN..TARGET_DELTA_MAX) {
            "targetDeltaMgdl must be [$TARGET_DELTA_MIN, $TARGET_DELTA_MAX], got $targetDeltaMgdl"
        }
        require(crFactor in CR_MIN..CR_MAX) {
            "crFactor must be [$CR_MIN, $CR_MAX], got $crFactor"
        }
        require(basalFactor in BASAL_MIN..BASAL_MAX) {
            "basalFactor must be [$BASAL_MIN, $BASAL_MAX], got $basalFactor"
        }
    }

    companion object {

        const val ISF_MIN = 0.80
        const val ISF_MAX = 1.40
        const val TARGET_DELTA_MIN = -9.0   // -0.5 mmol/L
        const val TARGET_DELTA_MAX = 9.0    // +0.5 mmol/L
        const val CR_MIN = 0.80
        const val CR_MAX = 1.10
        const val BASAL_MIN = 0.0
        const val BASAL_MAX = 1.50          // >1 only reached by illness; a basal cut always wins

        val NEUTRAL = SituationLevers(
            isfFactor = 1.0,
            targetDeltaMgdl = 0.0,
            crFactor = 1.0,
            basalFactor = 1.0,
        )
    }
}

/**
 * Pure policy that turns a [ContextSnapshot] into [SituationLevers] and applies them to a
 * [LoopProfile] within hard child-safe limits. No side effects, no logging, no live-loop calls.
 */
object ContextSituationPolicy {

    // --- weight-tied SMB ceiling ---
    const val SMB_CEIL_PER_KG = 0.020   // U per kg -> 25 kg = 0.50 U, 40 kg = 0.80 U
    const val SMB_CEIL_MIN_U = 0.10
    const val SMB_CEIL_MAX_U = 1.50
    const val WEIGHT_MIN_KG = 10.0      // same floor as AutoDrive
    const val WEIGHT_MAX_KG = 250.0

    // --- interval policy mirror (same shape as SmbIntervalPolicy) ---
    const val INTERVAL_MAX_MIN = 10
    const val LOW_BG_INTERVAL_MIN = 5
    const val LOW_BG_MGDL = 120.0

    // --- profile adjust limits ---
    const val TARGET_ABS_FLOOR_MGDL = 90.0   // never aim below 5.0 mmol/L

    /** Per-SMB ceiling in U, scaled by the live weight and clamped so a wrong weight cannot blow it up. */
    fun smbCeilingU(weightKg: Double, perKg: Double = SMB_CEIL_PER_KG): Double {
        val w = weightKg.coerceIn(WEIGHT_MIN_KG, WEIGHT_MAX_KG)
        return (perKg * w).coerceIn(SMB_CEIL_MIN_U, SMB_CEIL_MAX_U)
    }

    /**
     * SMB interval = configured interval + situation extra, capped at the max. When BG is low the
     * floor wins and the extra is dropped (safety). Mirrors SmbIntervalPolicy.
     */
    fun effectiveIntervalMin(configuredMin: Int, extraMin: Int, bgMgdl: Double): Int {
        val base = configuredMin.coerceIn(1, INTERVAL_MAX_MIN)
        return if (bgMgdl < LOW_BG_MGDL) maxOf(base, LOW_BG_INTERVAL_MIN)
        else (base + extraMin).coerceAtMost(INTERVAL_MAX_MIN)
    }

    /** Compose the levers of all active intents, safety first, then clamp. */
    fun leversFor(snapshot: ContextSnapshot, currentBgMgdl: Double): SituationLevers {
        if (snapshot.intentCount == 0) return SituationLevers.NEUTRAL

        var isf = 1.0
        var target = 0.0
        var cr = 1.0
        var basalCut = 1.0     // lowest basal from safe-cutting intents
        var basalRaise = 1.0   // highest basal from resistance (illness); used only if nothing cuts

        fun applyCutting(l: SituationLevers) {
            isf *= l.isfFactor
            target += l.targetDeltaMgdl
            cr *= l.crFactor
            basalCut = minOf(basalCut, l.basalFactor)
        }

        // Hypo recovery: strongest protection.
        if (snapshot.hasHypoRecovery) applyCutting(hypoRecoveryLevers(snapshot.hypoRecoveryIntensity))
        // Activity (movement, heat is treated as light activity by the caller).
        if (snapshot.hasActivity) applyCutting(activityLevers(snapshot.activityIntensity))
        // Alcohol: strong, delayed hypo risk -> safe direction only.
        if (snapshot.hasAlcohol) applyCutting(alcoholLevers())
        // Everyday child situations: only lower insulin, basal always x1.00.
        if (snapshot.situationKinds.isNotEmpty()) applyCutting(situationLevers(snapshot.situationKinds))

        // Illness: resistance only when BG is high; otherwise protective (illness can also cause lows).
        if (snapshot.hasIllness) {
            val l = illnessLevers(snapshot.illnessIntensity, currentBgMgdl)
            isf *= l.isfFactor
            target += l.targetDeltaMgdl
            cr *= l.crFactor
            if (l.basalFactor < 1.0) basalCut = minOf(basalCut, l.basalFactor)
            else basalRaise = maxOf(basalRaise, l.basalFactor)
        }
        // Stress: mild resistance only when BG is high; otherwise neutral.
        if (snapshot.hasStress) {
            val l = stressLevers(snapshot.stressIntensity, currentBgMgdl)
            isf *= l.isfFactor
            target += l.targetDeltaMgdl
            cr *= l.crFactor
        }

        // Safety: any basal cut always wins over a resistance raise.
        val basal = if (basalCut < 1.0) basalCut else basalRaise

        return SituationLevers(
            isfFactor = isf.coerceIn(SituationLevers.ISF_MIN, SituationLevers.ISF_MAX),
            targetDeltaMgdl = target.coerceIn(SituationLevers.TARGET_DELTA_MIN, SituationLevers.TARGET_DELTA_MAX),
            crFactor = cr.coerceIn(SituationLevers.CR_MIN, SituationLevers.CR_MAX),
            basalFactor = basal.coerceIn(SituationLevers.BASAL_MIN, SituationLevers.BASAL_MAX),
        )
    }

    /** Apply levers to a profile within hard child-safe limits. Pure: returns a new profile. */
    fun adjustProfile(profile: LoopProfile, levers: SituationLevers): LoopProfile {
        val newIsf = (profile.isfMgdlPerU * levers.isfFactor)
            .coerceIn(profile.isfMgdlPerU * SituationLevers.ISF_MIN, profile.isfMgdlPerU * SituationLevers.ISF_MAX)
        val newTarget = (profile.targetMgdl + levers.targetDeltaMgdl)
            .coerceIn(
                profile.targetMgdl + SituationLevers.TARGET_DELTA_MIN,
                profile.targetMgdl + SituationLevers.TARGET_DELTA_MAX
            )
            .coerceAtLeast(TARGET_ABS_FLOOR_MGDL)
        val newBasal = (profile.basalProfileUph * levers.basalFactor)
            .coerceIn(0.0, profile.basalProfileUph * SituationLevers.BASAL_MAX)
        return profile.copy(
            targetMgdl = newTarget,
            isfMgdlPerU = newIsf,
            basalProfileUph = newBasal,
        )
    }

    // --- per-intent lever tables (see aimi-situacii-nauka.md, group by group) ---

    private fun activityLevers(intensity: Intensity?): SituationLevers = when (intensity) {
        Intensity.LOW     -> SituationLevers(isfFactor = 1.15, targetDeltaMgdl = 5.0, crFactor = 0.90, basalFactor = 1.00)
        Intensity.MEDIUM  -> SituationLevers(isfFactor = 1.20, targetDeltaMgdl = 9.0, crFactor = 0.85, basalFactor = 0.80)
        Intensity.HIGH    -> SituationLevers(isfFactor = 1.30, targetDeltaMgdl = 9.0, crFactor = 0.80, basalFactor = 0.50)
        Intensity.EXTREME -> SituationLevers(isfFactor = 1.40, targetDeltaMgdl = 9.0, crFactor = 0.80, basalFactor = 0.50)
        null              -> SituationLevers.NEUTRAL
    }

    private fun hypoRecoveryLevers(intensity: Intensity?): SituationLevers = when (intensity) {
        Intensity.LOW     -> SituationLevers(isfFactor = 1.15, targetDeltaMgdl = 9.0, crFactor = 1.00, basalFactor = 0.40)
        null              -> SituationLevers.NEUTRAL
        else              -> SituationLevers(isfFactor = 1.15, targetDeltaMgdl = 9.0, crFactor = 1.00, basalFactor = 0.30)
    }

    /**
     * Levers of the active child situations. When several are active, each lever takes the
     * strongest protective value of them (highest ISF, highest target, lowest CR); they do not
     * multiply. Basal is ALWAYS 1.00: these situations do not touch basal at all.
     */
    internal fun situationLevers(kinds: List<SituationKind>): SituationLevers {
        if (kinds.isEmpty()) return SituationLevers.NEUTRAL
        return SituationLevers(
            isfFactor = kinds.maxOf { it.isfFactor },
            targetDeltaMgdl = kinds.maxOf { it.targetDeltaMgdl },
            crFactor = kinds.minOf { it.crFactor },
            basalFactor = SITUATION_BASAL_FACTOR,
        )
    }

    /** Basal factor of every child situation. Fixed: the v11 rule is "basal is not touched". */
    const val SITUATION_BASAL_FACTOR = 1.00

    private fun alcoholLevers(): SituationLevers =
        SituationLevers(isfFactor = 1.15, targetDeltaMgdl = 9.0, crFactor = 1.00, basalFactor = 0.70)

    private fun illnessLevers(intensity: Intensity?, bgMgdl: Double): SituationLevers = when {
        intensity == null                                 -> SituationLevers.NEUTRAL
        bgMgdl > 160.0 && intensity >= Intensity.MEDIUM    -> SituationLevers(isfFactor = 0.85, targetDeltaMgdl = -9.0, crFactor = 1.10, basalFactor = 1.10)
        bgMgdl > 130.0                                     -> SituationLevers(isfFactor = 0.95, targetDeltaMgdl = 0.0, crFactor = 1.05, basalFactor = 1.05)
        else                                               -> SituationLevers(isfFactor = 1.05, targetDeltaMgdl = 5.0, crFactor = 1.00, basalFactor = 1.00)
    }

    private fun stressLevers(intensity: Intensity?, bgMgdl: Double): SituationLevers = when {
        intensity == null                              -> SituationLevers.NEUTRAL
        bgMgdl > 150.0 && intensity >= Intensity.HIGH  -> SituationLevers(isfFactor = 0.95, targetDeltaMgdl = -5.0, crFactor = 1.00, basalFactor = 1.00)
        else                                           -> SituationLevers.NEUTRAL
    }
}
