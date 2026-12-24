package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import kotlin.math.abs

/**
 * Observateur temps réel de l'action insulinique.
 * 
 * Détecte:
 * - Onset réel (quand l'insuline commence vraiment à agir)
 * - Stage d'activité (RISING/PEAK/FALLING/TAIL)
 * - Time-to-peak et time-to-end
 * - Residual effect (aire restante)
 */
class RealTimeInsulinObserver(private val preferences: Preferences? = null) {

    companion object {
        /**
         * IOB needed to start an onset estimate, in hours of profile basal.
         * At 1 U/h this gives the old 0.5 U threshold. It scales with the profile,
         * not body weight. This scale is a model choice, not proof of absorption.
         */
        internal const val ONSET_IOB_BASAL_HOURS = 0.5

        /** Keep the old 1:5 gap between the reset and start thresholds. */
        internal const val RESET_IOB_BASAL_HOURS = 0.1
    }

    
    // État interne
    private var lastOnsetConfirmedAt: Long = preferences?.get(AimiLongKey.InsulinObserverOnsetAt) ?: 0L
    private var episodeBolusAtMs = preferences?.get(AimiLongKey.InsulinObserverEpisodeBolusAt) ?: 0L
    private var onsetSource = if (lastOnsetConfirmedAt > 0L) "restored" else "none"
    private val bgSlopeHistory = ArrayDeque<Double>(4)
    private val correlationHistory = ArrayDeque<Double>(3)
    
    /**
     * Reset l'observateur (ex: après un long gap sans insuline)
     */
    fun reset() {
        saveOnset(0L)
        saveEpisodeBolus(0L)
        onsetSource = "none"
        bgSlopeHistory.clear()
        correlationHistory.clear()
    }
    
    /**
     * Met à jour l'observateur avec nouvelles données.
     *
     * @param minutesToPeak minutes remaining until insulin activity peak (not absolute peak time).
     *   Prefer [InsulinActionProfiler] `peakMinutes` / state `timeToPeakMin`. Negative → past peak.
     * @param profileBasalUPerHour scheduled profile basal before tick adjustments, in U/h.
     * @param lastBolusAtMs time of the latest recorded bolus or SMB. Zero means unknown.
     * @param insulinPeakMinutes absolute peak delay from the insulin profile, not time left to peak.
     */
    fun update(
        currentBg: Double,
        bgDelta: Double,
        iobTotal: Double,
        iobActivityNow: Double,
        iobActivityIn30: Double,
        minutesToPeak: Int,
        diaHours: Double,
        carbsActiveG: Double,
        now: Long,
        profileBasalUPerHour: Double,
        lastBolusAtMs: Long = 0L,
        insulinPeakMinutes: Double = 0.0,
    ): InsulinActionState {
        
        // Invalid inputs cannot confirm onset or keep a saved confirmation alive.
        if (now <= 0L || !profileBasalUPerHour.isFinite() || profileBasalUPerHour <= 0.0 ||
            !iobTotal.isFinite() || !bgDelta.isFinite() || !currentBg.isFinite() ||
            !iobActivityNow.isFinite() || iobActivityNow < 0.0 ||
            !diaHours.isFinite() || diaHours <= 0.0 ||
            iobTotal <= profileBasalUPerHour * RESET_IOB_BASAL_HOURS
        ) {
            reset()
            return InsulinActionState.default()
        }
        
        // A saved mark cannot outlive DIA or survive a clock moving behind it.
        if (lastOnsetConfirmedAt < 0L || lastOnsetConfirmedAt > now ||
            (lastOnsetConfirmedAt > 0L && now - lastOnsetConfirmedAt >= diaHours * 3_600_000.0)
        ) reset()
        if (episodeBolusAtMs < 0L || episodeBolusAtMs > now ||
            (episodeBolusAtMs > 0L && now - episodeBolusAtMs >= diaHours * 3_600_000.0)
        ) reset()
        // Keep the first known dose while this episode has IOB. New SMBs must not restart its timer.
        if (episodeBolusAtMs == 0L && lastBolusAtMs > 0L && lastBolusAtMs <= now &&
            now - lastBolusAtMs < diaHours * 3_600_000.0
        ) saveEpisodeBolus(lastBolusAtMs)

        // 1. Calcul BG slope lissé (EMA)
        val bgSlope = computeSmoothedSlope(bgDelta)
        
        // 2. Drive insulinique attendu (négatif si insuline devrait baisser BG)
        // Approximation: iobActivity * 50 mg/dL/h (ajustable)
        val expectedDrive = -iobActivityNow * 50.0
        
        // 3. Corrélation slope vs drive (neutraliser effet glucides)
        val carbNeutralizer = if (carbsActiveG > 5.0) 0.5 else 1.0
        val correlation = computeCorrelation(bgSlope, expectedDrive) * carbNeutralizer
        
        // 4. Détection onset
        val onsetConfirmed = detectOnset(
            correlation, iobTotal, profileBasalUPerHour, now, lastBolusAtMs, insulinPeakMinutes, diaHours, iobActivityNow
        )
        val onsetConfidence = correlation.coerceIn(0.0, 1.0)
        val timeSinceOnset = if (onsetConfirmed && lastOnsetConfirmedAt > 0L) {
            (now - lastOnsetConfirmedAt) / 60000.0
        } else {
            0.0
        }
        
        // 5. Stage détection — minutes-to-peak, never absolute peak minutes
        val stage = detectActivityStage(iobActivityNow, minutesToPeak, timeSinceOnset, diaHours)
        
        // 6. Time-to-peak/end
        val timeToPeak = if (stage == ActivityStage.RISING || stage == ActivityStage.PEAK) {
            minutesToPeak.coerceAtLeast(0)
        } else {
            0
        }
        val timeToEnd = estimateTimeToEnd(diaHours, timeSinceOnset)
        
        // 7. Residual effect (aire restante / aire totale)
        val residual = computeResidualEffect(timeSinceOnset, diaHours, stage)
        val effectiveIob = iobTotal * iobActivityNow
        
        // 8. Reason (debug)
        val reason = buildReason(onsetConfirmed, stage, correlation, residual)
        
        return InsulinActionState(
            onsetConfirmed = onsetConfirmed,
            onsetFromMeasurement = onsetConfirmed && onsetSource == "slope_alignment",
            onsetConfidenceScore = onsetConfidence,
            timeSinceOnsetMin = timeSinceOnset,
            activityNow = iobActivityNow,
            activityStage = stage,
            timeToPeakMin = timeToPeak,
            timeToEndMin = timeToEnd,
            residualEffect = residual,
            effectiveIob = effectiveIob,
            reason = reason
        )
    }
    
    private fun computeSmoothedSlope(bgDelta: Double): Double {
        bgSlopeHistory.addLast(bgDelta)
        if (bgSlopeHistory.size > 4) bgSlopeHistory.removeFirst()
        return if (bgSlopeHistory.isNotEmpty()) {
            bgSlopeHistory.average()
        } else {
            bgDelta
        }
    }
    
    private fun computeCorrelation(bgSlope: Double, expectedDrive: Double): Double {
        // Corrélation simple: si slope et drive vont dans même sens
        // expectedDrive négatif (insuline baisse BG) et bgSlope négatif → corrélation positive
        val alignment = if (bgSlope * expectedDrive > 0) 1.0 else -1.0
        val magnitude = abs(bgSlope) / (abs(expectedDrive) + 1.0)
        return (alignment * magnitude).coerceIn(-1.0, 1.0)
    }
    
    private fun saveOnset(timestampMs: Long) {
        if (lastOnsetConfirmedAt == timestampMs) return
        lastOnsetConfirmedAt = timestampMs
        preferences?.put(AimiLongKey.InsulinObserverOnsetAt, timestampMs)
    }

    private fun saveEpisodeBolus(timestampMs: Long) {
        if (episodeBolusAtMs == timestampMs) return
        episodeBolusAtMs = timestampMs
        preferences?.put(AimiLongKey.InsulinObserverEpisodeBolusAt, timestampMs)
    }

    private fun detectOnset(
        correlation: Double,
        iobTotal: Double,
        profileBasalUPerHour: Double,
        now: Long,
        lastBolusAtMs: Long,
        insulinPeakMinutes: Double,
        diaHours: Double,
        activityNow: Double,
    ): Boolean {
        correlationHistory.addLast(correlation)
        if (correlationHistory.size > 3) correlationHistory.removeFirst()

        val stableCorrelation = correlationHistory.size >= 3 && correlationHistory.all { it > 0.5 }
        val sufficientIob = iobTotal > profileBasalUPerHour * ONSET_IOB_BASAL_HOURS
        val doseAgeMinutes = (now - episodeBolusAtMs) / 60_000.0
        // This is a timing estimate, not observed absorption. Missing history cannot enable it.
        val pastDosePeak = episodeBolusAtMs > 0L && episodeBolusAtMs <= now && lastBolusAtMs <= now &&
            insulinPeakMinutes.isFinite() && insulinPeakMinutes > 0.0 &&
            insulinPeakMinutes < diaHours * 60.0 &&
            doseAgeMinutes > insulinPeakMinutes && doseAgeMinutes < diaHours * 60.0 &&
            activityNow > 0.0

        if (sufficientIob && lastOnsetConfirmedAt == 0L && (stableCorrelation || pastDosePeak)) {
            onsetSource = if (stableCorrelation) "slope_alignment" else "elapsed_peak"
            saveOnset(now)
        }
        return lastOnsetConfirmedAt > 0L
    }

    private fun detectActivityStage(
        activityNow: Double, 
        timeToPeak: Int, 
        timeSinceOnset: Double,
        diaHours: Double
    ): ActivityStage {
        val progressPct = timeSinceOnset / (diaHours * 60.0)
        
        return when {
            timeToPeak in 1..15 -> ActivityStage.PEAK      // Within 15 min of peak
            timeToPeak > 15 -> ActivityStage.RISING         // Still before peak
            progressPct > 0.7 || activityNow < 0.2 -> ActivityStage.TAIL  // >70% or weak activity
            else -> ActivityStage.FALLING                   // Post-peak
        }
    }
    
    private fun estimateTimeToEnd(diaHours: Double, timeSinceOnset: Double): Int {
        val totalDurationMin = diaHours * 60.0
        val remaining = totalDurationMin - timeSinceOnset
        return remaining.coerceAtLeast(0.0).toInt()
    }
    
    private fun computeResidualEffect(timeSinceOnset: Double, diaHours: Double, stage: ActivityStage): Double {
        // Approximation aire restante Weibull
        // Pic à ~1/3 du DIA, puis decay exponentiel
        val progress = timeSinceOnset / (diaHours * 60.0)
        
        return when (stage) {
            ActivityStage.RISING -> 0.9 - progress * 0.2   // Quasi tout reste avant pic
            ActivityStage.PEAK -> 0.7                       // 70% après pic
            ActivityStage.FALLING -> 0.5 - progress * 0.3   // Décroissance
            ActivityStage.TAIL -> 0.2 - progress * 0.2      // Queue résiduelle
        }.coerceIn(0.0, 1.0)
    }
    
    private fun buildReason(onset: Boolean, stage: ActivityStage, corr: Double, residual: Double): String {
        val onsetStr = if (onset) "✓" else "✗"
        return "onset=$onsetStr source=$onsetSource stage=$stage corr=${aimiFmt2(corr)} resid=${aimiFmt2(residual)}"
    }
}
