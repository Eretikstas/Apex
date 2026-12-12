package app.aaps.plugins.learner

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A part of the day the CR card looks at. Hours [fromHour] until [toHour] (not included); the night goes over midnight. */
enum class CrSlot(val fromHour: Int, val toHour: Int) {

    MORNING(6, 11), DAY(11, 17), EVENING(17, 22), NIGHT(22, 30);

    /** The hours of the day (0-23) in this part. */
    val hours: List<Int> get() = (fromHour until toHour).map { it % 24 }

    fun has(hour: Int): Boolean = hour in hours

    companion object {

        fun of(hour: Int): CrSlot = entries.first { it.has(hour) }
    }
}

/** Why a meal was not used (the learning quality filter, after the AIMI `learningQuality` idea). */
enum class CrSkip { SMALL, NO_BOLUS, OVERLAP, AFTER_LOW, GAPS, CANNULA, NO_MEASURE, NO_PROFILE }

/**
 * One part of the day: [meals] clean meals, [lowMeals] of them with glucose under 70 mg/dL within 4 h after, the
 * median real CR (g/U) and the CR the loop used (profile at the running percentage). [factor] is the proposed change
 * of the profile CR in this part of the day (1.0 = none).
 */
data class CrGroup(
    val slot: CrSlot, val meals: Int, val lowMeals: Int, val realCr: Double?, val usedCr: Double, val factor: Double,
    val check: LearnCheck = LearnCheck(),
    /** Median of real CR / CR in effect then over the meals, null without meals. */
    val ratio: Double? = null,
)

enum class Confidence { LOW, MEDIUM, HIGH }

/**
 * The learner checks its own result (user 12.12, "self-check"):
 * - [confidence] from the number of meals and how much their CR differs (the spread),
 * - validation: the CR learned from the older half of the meals must predict the insulin of the newer half better than
 *   the CR the loop used ([errUsedU], [errLearnedU]: mean error in units); [confirmed] null when too few meals,
 * - [drift]: the newer half differs from the older half by more than 25 % (the body changes now: no proposal yet),
 * - [profileChanged]: the profile CR was not the same for all meals (each meal is compared with its own).
 */
data class LearnCheck(
    val confidence: Confidence = Confidence.LOW,
    val spreadPct: Double = 0.0,
    val confirmed: Boolean? = null,
    val errUsedU: Double = 0.0,
    val errLearnedU: Double = 0.0,
    val drift: Boolean = false,
    val profileChanged: Boolean = false,
)

data class CrCard(val groups: List<CrGroup>, val used: Int, val skipped: Map<CrSkip, Int>) {

    /** The one part of the day to change: the biggest change. */
    val proposal: CrGroup? get() = groups.filter { it.factor != 1.0 }.maxByOrNull { abs(it.factor - 1.0) }
}

/** A waiting CR proposal: the profile, when, the part of the day and the hours with old and new CR. */
data class CrProposal(val profileName: String, val madeAt: Long, val slot: CrSlot, val changes: List<BasalChange>, val meals: Int, val realCr: Double, val usedCr: Double)

/**
 * The CR card (user 12.12): the real CR of clean meals by part of the day.
 *
 * A meal is a carb entry of [MIN_CARBS_G] g or more with a bolus from 15 min before to 30 min after it. The real CR is
 * carbs / insulin needed, where the insulin needed is the insulin above the profile basal in the 4 h from 15 min before
 * the meal, plus what the glucose change at the end asks for (glucose higher at the end = more was needed). Hypo carbs
 * eaten in these 4 h count as eaten carbs, so a meal that ended in a low counts as "too much insulin" and is NOT dropped.
 *
 * Data quality (what is dropped, and why, is shown): another meal 3 h before or during the 4 h (the insulin cannot be
 * split), a low or hypo carbs in the 2 h before (a rebound, not the meal), more than a quarter of the readings missing,
 * a cannula older than 72 h or changed in the window.
 *
 * Safety: a change of at most 10 % at a time, only when the real CR is at least 10 % away and from [MIN_MEALS] meals. A
 * stronger CR (more insulin) is never proposed when 20 % or more of the meals in that part of the day ended in a low.
 */
object CrCardEngine {

    const val DAYS = 14
    const val MIN_CARBS_G = 10.0
    const val MIN_MEALS = 4
    const val LOW_MGDL = 70.0
    const val STEP = 0.10
    const val MAX_LOW_SHARE_FOR_STRONGER = 0.20

    private const val STEP_MIN = 5
    private const val WINDOW = 48          // 4 h in 5 min steps
    private const val BEFORE = 3           // 15 min before the meal
    private const val BOLUS_AFTER = 6      // 30 min after
    private const val QUIET_BEFORE = 36    // 3 h without another meal before
    private const val LOW_BEFORE = 24      // 2 h without a low before
    private const val MAX_CANNULA_H = 72.0
    private const val MIN_NEED_U = 0.3

    /** [usedCr]: the CR of the profile in effect at the meal; [needU] the insulin it really needed; [eatenG] all carbs. */
    data class Meal(
        val index: Int, val hour: Int, val carbsG: Double, val realCr: Double, val lowAfter: Boolean,
        val usedCr: Double = 0.0, val needU: Double = 0.0, val eatenG: Double = 0.0,
    ) {

        /** Real CR / used CR: above 1 = the profile CR was too small (too much insulin). */
        val ratio: Double get() = if (usedCr > 0.0) realCr / usedCr else 1.0
    }

    /**
     * @param profileBasal the basal of the running profile per hour (at the running percentage), U/h
     * @param usedCr the CR the loop used per hour (profile CR at the running percentage), g/U
     * @param isfMgdl the ISF of the running profile, mg/dL per U
     */
    fun meals(steps: List<LearnerStep>, profileBasal: DoubleArray, isfMgdl: Double, skipped: MutableMap<CrSkip, Int>, usedCr: DoubleArray? = null): List<Meal> {
        val out = ArrayList<Meal>()
        fun skip(r: CrSkip) { skipped[r] = (skipped[r] ?: 0) + 1 }
        // Profile history known: a meal with a step of unknown profile is skipped, not filled with today's profile.
        val history = steps.any { it.profileBasalU != null || it.icG != null }
        fun profileUnknown(meal: Int): Boolean = history &&
            (steps[meal].icG == null || steps[meal].isfMgdl == null || (meal - BEFORE until meal + WINDOW).any { steps[it].profileBasalU == null })
        var i = 0
        while (i < steps.size) {
            if (steps[i].mealG <= 0.0) { i++; continue }
            // One meal = the entries of the first 15 min.
            val carbs = (i until min(steps.size, i + 3)).sumOf { steps[it].mealG }
            val next = i + 3
            when {
                carbs < MIN_CARBS_G -> skip(CrSkip.SMALL)
                i - QUIET_BEFORE < 0 || i + WINDOW > steps.size -> {} // not a whole window: not counted at all
                (i - QUIET_BEFORE until i).any { steps[it].mealG > 0.0 } ||
                    (next until i + WINDOW).any { steps[it].mealG > 0.0 } -> skip(CrSkip.OVERLAP)
                (max(0, i - BEFORE) until min(steps.size, i + BOLUS_AFTER + 1)).none { steps[it].bolusU >= 0.1 } -> skip(CrSkip.NO_BOLUS)
                (i - LOW_BEFORE until i).any { s -> steps[s].hypoG > 0.0 || (steps[s].bgMgdl ?: 999.0) < LOW_MGDL } -> skip(CrSkip.AFTER_LOW)
                cannulaBad(steps, i) -> skip(CrSkip.CANNULA)
                profileUnknown(i) -> skip(CrSkip.NO_PROFILE)
                else -> {
                    val window = (i until i + WINDOW).map { steps[it] }
                    val missing = window.count { it.bgMgdl == null }
                    val start = steps[i].bgMgdl ?: steps[i - 1].bgMgdl
                    val end = window.takeLast(3).mapNotNull { it.bgMgdl }.takeIf { it.isNotEmpty() }?.average()
                    if (missing > WINDOW / 4 || start == null || end == null) skip(CrSkip.GAPS)
                    else {
                        val from = i - BEFORE
                        // The basal and ISF in effect then (profile history), today's profile only when not known.
                        val extra = (from until i + WINDOW).sumOf { s -> steps[s].insulinU - (steps[s].profileBasalU ?: profileBasal[steps[s].hour]) * STEP_MIN / 60.0 }
                        val isf = steps[i].isfMgdl?.takeIf { it > 0.0 } ?: isfMgdl
                        val need = extra + (end - start) / isf
                        val eaten = carbs + window.sumOf { it.hypoG }
                        val used = steps[i].icG?.takeIf { it > 0.0 } ?: usedCr?.get(steps[i].hour) ?: 0.0
                        if (need < MIN_NEED_U) skip(CrSkip.NO_MEASURE)
                        else out += Meal(i, steps[i].hour, carbs, eaten / need, window.any { (it.bgMgdl ?: 999.0) < LOW_MGDL }, used, need, eaten)
                    }
                }
            }
            i = next
        }
        return out
    }

    private fun cannulaBad(steps: List<LearnerStep>, i: Int): Boolean {
        val age = steps[i].cannulaAgeH ?: return false
        if (age > MAX_CANNULA_H) return true
        val endAge = steps[min(steps.size - 1, i + WINDOW - 1)].cannulaAgeH ?: return false
        return endAge < age
    }

    fun card(steps: List<LearnerStep>, profileBasal: DoubleArray, usedCr: DoubleArray, isfMgdl: Double): CrCard {
        val skipped = HashMap<CrSkip, Int>()
        val meals = meals(steps, profileBasal, isfMgdl, skipped, usedCr)
        val groups = CrSlot.entries.map { slot ->
            val inSlot = meals.filter { slot.has(it.hour) }
            val used = slot.hours.map { usedCr[it] }.average()
            val real = median(inSlot.map { it.realCr })
            val lows = inSlot.count { it.lowAfter }
            // Each meal against the CR in effect then: the change is real CR / used CR, applied to today's CR.
            val ratio = median(inSlot.map { it.ratio })
            val check = check(inSlot)
            val base = factor(inSlot.size, lows, ratio?.let { it * used }, used)
            // A proposal only when the learner's own check agrees: confirmed on the newer meals, no drift, not low confidence.
            val gated = if (base != 1.0 && (check.confirmed != true || check.drift || check.confidence == Confidence.LOW)) 1.0 else base
            CrGroup(slot, inSlot.size, lows, real, used, gated, check, ratio)
        }
        return CrCard(groups, meals.size, skipped)
    }

    const val DRIFT = 0.25
    private const val SPREAD_HIGH = 0.25
    private const val SPREAD_MEDIUM = 0.40
    private const val MIN_HIGH = 8

    /** The self-check of one part of the day (see [LearnCheck]). [meals] in time order. */
    fun check(meals: List<Meal>): LearnCheck {
        val profileChanged = meals.map { it.usedCr }.let { u -> u.isNotEmpty() && (u.max() - u.min()) > 0.05 * u.max() }
        if (meals.size < MIN_MEALS) return LearnCheck(profileChanged = profileChanged)
        val ratios = meals.map { it.ratio }
        val mean = ratios.average()
        val spread = if (mean > 0.0) sqrt(ratios.sumOf { (it - mean) * (it - mean) } / ratios.size) / mean else 1.0
        val older = meals.take(meals.size / 2)
        val newer = meals.drop(meals.size / 2)
        val learned = median(older.map { it.ratio }) ?: 1.0
        val errUsed = newer.map { abs(it.eatenG / it.usedCr - it.needU) }.average()
        val errLearned = newer.map { abs(it.eatenG / (it.usedCr * learned) - it.needU) }.average()
        val all = median(ratios) ?: 1.0
        val sameSide = (learned - 1.0) * (all - 1.0) > 0.0
        val confirmed = sameSide && errLearned < errUsed * 0.95
        val newerRatio = median(newer.map { it.ratio }) ?: learned
        val drift = learned > 0.0 && abs(newerRatio / learned - 1.0) > DRIFT
        val confidence = when {
            meals.size >= MIN_HIGH && spread < SPREAD_HIGH && confirmed -> Confidence.HIGH
            spread < SPREAD_MEDIUM                                      -> Confidence.MEDIUM
            else                                                        -> Confidence.LOW
        }
        return LearnCheck(confidence, spread * 100.0, confirmed, errUsed, errLearned, drift, profileChanged)
    }

    /** The proposed change of the CR (new = old x factor), or 1.0. */
    fun factor(meals: Int, lows: Int, realCr: Double?, usedCr: Double): Double {
        if (meals < MIN_MEALS || realCr == null || usedCr <= 0.0) return 1.0
        val ratio = realCr / usedCr
        if (abs(ratio - 1.0) < STEP) return 1.0
        // A smaller CR = more insulin: not while this part of the day often ends in a low.
        if (ratio < 1.0 && lows.toDouble() / meals >= MAX_LOW_SHARE_FOR_STRONGER) return 1.0
        return if (ratio > 1.0) 1.0 + STEP else 1.0 - STEP
    }

    /** The new profile CR for each hour of [slot]: old x factor, rounded to 0.1 g/U. */
    fun changes(slot: CrSlot, profileCr: DoubleArray, factor: Double): List<BasalChange> =
        slot.hours.map { h -> BasalChange(h, profileCr[h], (profileCr[h] * factor * 10.0).roundToInt() / 10.0) }

    private fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }
}
