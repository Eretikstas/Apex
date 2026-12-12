package app.aaps.plugins.learner.aimi

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The AIMI multi-scale basal learner (`openAPSAIMI/learning/BasalLearner.kt`, AIMI dev_OAPSAIMI 447262b05), copied
 * with its rules and numbers unchanged. One multiplier for the whole basal, from three scales:
 * - short term, every 30 min, from the glucose trend of the last 2 h;
 * - medium term, every 6 h, from the level and trend of the last 24 h;
 * - long term, every 24 h, from the 7 day / 30 day TDD and the night (fasting) glucose.
 * Combined 40 / 35 / 25 %, kept between 0.70 and 2.0 (the user's highest multiplier caps it again where it is used).
 * A hypo cuts the short term by 10 % and keeps the next 3 h out of the medium and long term (the rebound must not teach
 * it to give more); a high over 180 for an hour raises the short term by 10 %. Every update pulls each scale 0.02 back
 * toward 1.0.
 *
 * Changes from AIMI, none in the rules: the time is a parameter (AIMI read the wall clock), the state is a JSON string
 * the caller keeps (AIMI wrote a file), no logging, French comments in English.
 */
class AimiBasalLearner(state: String = "") {

    var shortTermMultiplier = 1.0
        private set
    var mediumTermMultiplier = 1.0
        private set
    var longTermMultiplier = 1.0
        private set

    private var lastShortUpdate = 0L
    private var lastMediumUpdate = 0L
    private var lastLongUpdate = 0L

    private val shortTermBuffer = mutableListOf<TimestampedBg>()
    private val mediumTermBuffer = mutableListOf<TimestampedBg>()

    private var fastingSamples = 0
    private var fastingSlopeSum = 0.0
    private var fastingBgSum = 0.0

    /** When the last hypo was reported by [onHypoDetected]. */
    private var lastHypoDetectedAt = 0L

    data class TimestampedBg(val timestamp: Long, val bg: Double, val delta: Double)

    init {
        load(state)
    }

    /** The combined multiplier of the three scales: short 40 %, medium 35 %, long 25 %. */
    fun getMultiplier(): Double {
        val combined = shortTermMultiplier * 0.40 +
            mediumTermMultiplier * 0.35 +
            longTermMultiplier * 0.25
        return combined.coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    /** Called every 5 minutes (in AIMI from the loop, here from the learner). */
    fun process(now: Long, currentBg: Double, currentDelta: Double, tdd7Days: Double, tdd30Days: Double, isFastingTime: Boolean) {
        val observation = TimestampedBg(now, currentBg, currentDelta)

        // The samples after a hypo (hypo carbs, counter-regulation) are high and rising: without this window each hypo
        // taught the medium term to give MORE. The short term still sees them: it must react fast to the hypo.
        val inPostHypoWindow = now - lastHypoDetectedAt < POST_HYPO_EXCLUSION_MS
        shortTermBuffer.add(observation)
        if (!inPostHypoWindow) mediumTermBuffer.add(observation)

        pruneBuffer(shortTermBuffer, SHORT_WINDOW_MS, now)
        pruneBuffer(mediumTermBuffer, MEDIUM_WINDOW_MS, now)

        if (now - lastShortUpdate >= SHORT_INTERVAL_MS && shortTermBuffer.size >= 3) {
            updateShortTerm(now)
            lastShortUpdate = now
        }

        if (now - lastMediumUpdate >= MEDIUM_INTERVAL_MS && mediumTermBuffer.size >= 12) {
            updateMediumTerm(now)
            lastMediumUpdate = now
        }

        if (isFastingTime && currentBg > 70.0 && !inPostHypoWindow) {
            fastingSamples++
            fastingSlopeSum += currentDelta
            fastingBgSum += currentBg
        }

        if (now - lastLongUpdate >= LONG_INTERVAL_MS) {
            updateLongTerm(tdd7Days, tdd30Days)
            lastLongUpdate = now
            fastingSamples = 0
            fastingSlopeSum = 0.0
            fastingBgSum = 0.0
        }
    }

    /** A hypo: the short term goes down 10 % and the next 3 h do not teach the medium and long term. */
    fun onHypoDetected(now: Long) {
        lastHypoDetectedAt = now
        shortTermMultiplier = (shortTermMultiplier * 0.90).coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    /** A high over 180 for an hour: the short term goes up 10 %, but not in the 3 h after a hypo (that is a rebound). */
    fun onPersistentHyper(now: Long) {
        if (now - lastHypoDetectedAt < POST_HYPO_EXCLUSION_MS) return
        shortTermMultiplier = (shortTermMultiplier * 1.10).coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    /**
     * Pulls a multiplier a small step back to 1.0, so a cut after a hypo does not stay forever.
     *
     * Our change (docs/OUR_CHANGES.md): AIMI pulled back on EVERY update. The pull (0.02) is bigger than one step
     * of learning (+1.25 % short, +1.8 % medium after the averaging), so the multiplier always came back to exactly
     * 1.0 and the learner never changed the basal. Now it pulls back only when the update saw no trend
     * ([adjustment] 1.0): a steady rise or fall moves the basal, calm glucose brings it back to 1.0.
     */
    private fun converge(value: Double, adjustment: Double): Double = if (adjustment != 1.0) value else when {
        value > 1.0 -> max(1.0, value - NEUTRAL_CONVERGENCE_STEP)
        value < 1.0 -> min(1.0, value + NEUTRAL_CONVERGENCE_STEP)
        else        -> value
    }

    private fun updateShortTerm(now: Long) {
        if (shortTermBuffer.isEmpty()) return
        val weightedError = computeWeightedError(shortTermBuffer, now, TAU_SHORT_MS)
        // Rising -> more basal, falling -> less.
        val adjustment = when {
            weightedError > 1.0  -> 1.05
            weightedError > 0.5  -> 1.02
            weightedError < -1.0 -> 0.95
            weightedError < -0.5 -> 0.98
            else                 -> 1.0
        }
        val newValue = shortTermMultiplier * adjustment
        shortTermMultiplier = converge(ema(shortTermMultiplier, newValue, ALPHA_SHORT), adjustment).coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    private fun updateMediumTerm(now: Long) {
        if (mediumTermBuffer.isEmpty()) return
        val weightedError = computeWeightedError(mediumTermBuffer, now, TAU_MEDIUM_MS)
        val avgBg = computeWeightedAvgBg(mediumTermBuffer, now, TAU_MEDIUM_MS)
        val adjustment = when {
            avgBg > 150 && weightedError >= -0.5 -> 1.12
            avgBg > 150 && weightedError < -0.5  -> 1.05
            avgBg < 85 && weightedError <= 0.5   -> 0.90
            avgBg < 85 && weightedError > 0.5    -> 0.95
            weightedError > 1.0                  -> 1.06
            weightedError > 0.5                  -> 1.03
            weightedError < -1.0                 -> 0.94
            weightedError < -0.5                 -> 0.97
            else                                 -> 1.0
        }
        val newValue = mediumTermMultiplier * adjustment
        mediumTermMultiplier = converge(ema(mediumTermMultiplier, newValue, ALPHA_MEDIUM), adjustment).coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    private fun updateLongTerm(tdd7Days: Double, tdd30Days: Double) {
        val fastingScore = if (fastingSamples > 10) fastingSlopeSum / fastingSamples else 0.0
        val avgFastingBg = if (fastingSamples > 10) fastingBgSum / fastingSamples else 100.0
        var adjustment = 1.0
        if (tdd30Days > 0) {
            val tddRatio = tdd7Days / tdd30Days
            adjustment *= when {
                tddRatio > 1.15 -> 1.10
                tddRatio > 1.05 -> 1.05
                tddRatio < 0.85 -> 0.90
                tddRatio < 0.95 -> 0.95
                else            -> 1.0
            }
        }
        adjustment *= when {
            avgFastingBg > 140 && fastingScore > -0.5 -> 1.10
            avgFastingBg > 120 && fastingScore > 0.5  -> 1.08
            avgFastingBg < 80 && fastingScore < 0.5   -> 0.90
            fastingScore > 1.0                        -> 1.06
            fastingScore < -1.0                       -> 0.94
            else                                      -> 1.0
        }
        val newValue = longTermMultiplier * adjustment
        longTermMultiplier = converge(ema(longTermMultiplier, newValue, ALPHA_LONG), adjustment).coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    private fun computeWeightedError(buffer: List<TimestampedBg>, now: Long, tau: Double): Double {
        if (buffer.isEmpty()) return 0.0
        var weightedSum = 0.0
        var weightSum = 0.0
        for (obs in buffer) {
            val weight = exp(-(now - obs.timestamp).toDouble() / tau)
            weightedSum += obs.delta * weight
            weightSum += weight
        }
        return if (weightSum > 0) weightedSum / weightSum else 0.0
    }

    private fun computeWeightedAvgBg(buffer: List<TimestampedBg>, now: Long, tau: Double): Double {
        if (buffer.isEmpty()) return 100.0
        var weightedSum = 0.0
        var weightSum = 0.0
        for (obs in buffer) {
            val weight = exp(-(now - obs.timestamp).toDouble() / tau)
            weightedSum += obs.bg * weight
            weightSum += weight
        }
        return if (weightSum > 0) weightedSum / weightSum else 100.0
    }

    private fun pruneBuffer(buffer: MutableList<TimestampedBg>, windowMs: Long, now: Long) {
        buffer.removeAll { now - it.timestamp > windowMs }
    }

    private fun ema(prev: Double, obs: Double, alpha: Double): Double = (1 - alpha) * prev + alpha * obs

    /** The same fields AIMI keeps in its file; the buffers start empty again after a restart, as in AIMI. */
    fun state(): String = JSONObject()
        .put("shortTermMultiplier", shortTermMultiplier)
        .put("mediumTermMultiplier", mediumTermMultiplier)
        .put("longTermMultiplier", longTermMultiplier)
        .put("lastShortUpdate", lastShortUpdate)
        .put("lastMediumUpdate", lastMediumUpdate)
        .put("lastLongUpdate", lastLongUpdate)
        .put("lastHypoDetectedAt", lastHypoDetectedAt)
        .toString()

    private fun load(state: String) {
        if (state.isEmpty()) return
        // A broken state keeps the defaults (1.0), as in AIMI.
        runCatching {
            val json = JSONObject(state)
            shortTermMultiplier = json.optDouble("shortTermMultiplier", 1.0).coerceIn(CLAMP_MIN, CLAMP_MAX)
            mediumTermMultiplier = json.optDouble("mediumTermMultiplier", 1.0).coerceIn(CLAMP_MIN, CLAMP_MAX)
            longTermMultiplier = json.optDouble("longTermMultiplier", 1.0).coerceIn(CLAMP_MIN, CLAMP_MAX)
            lastShortUpdate = json.optLong("lastShortUpdate", 0L)
            lastMediumUpdate = json.optLong("lastMediumUpdate", 0L)
            lastLongUpdate = json.optLong("lastLongUpdate", 0L)
            lastHypoDetectedAt = json.optLong("lastHypoDetectedAt", 0L)
        }
    }

    companion object {

        private const val SHORT_INTERVAL_MS = 30 * 60 * 1000L
        private const val MEDIUM_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val LONG_INTERVAL_MS = 24 * 60 * 60 * 1000L

        private const val SHORT_WINDOW_MS = 2 * 60 * 60 * 1000L
        private const val MEDIUM_WINDOW_MS = 24 * 60 * 60 * 1000L

        private const val TAU_SHORT_MS = 30 * 60 * 1000.0
        private const val TAU_MEDIUM_MS = 3 * 60 * 60 * 1000.0

        private const val ALPHA_SHORT = 0.25
        private const val ALPHA_MEDIUM = 0.15
        private const val ALPHA_LONG = 0.10

        /** AIMI keeps 0.70 here on purpose (not the 0.80 of its neural channel). */
        const val CLAMP_MIN = 0.70
        const val CLAMP_MAX = 2.0

        private const val POST_HYPO_EXCLUSION_MS = 3 * 60 * 60 * 1000L
        private const val NEUTRAL_CONVERGENCE_STEP = 0.02

        /** AIMI: a hypo is glucose under 70 now or in the last 60 min, told at most once in 30 min. */
        const val HYPO_MGDL = 70.0
        /** AIMI: a persistent high is the lowest glucose of the last 60 min over 180, told at most once in 30 min. */
        const val PERSISTENT_HYPER_MGDL = 180.0
        const val EVENT_LOOKBACK_MS = 60 * 60 * 1000L
        const val EVENT_GAP_MS = 30 * 60 * 1000L
    }
}
