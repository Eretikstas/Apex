package app.aaps.plugins.learner

import kotlin.math.abs
import kotlin.math.floor

/** The meal type the family picks for a split meal bolus. */
enum class MealType { FAST, NORMAL, SLOW }

/**
 * A split meal bolus: [totalU] is what the learner found for the meal, [firstU] was given at [madeAt], the rest waits
 * for the food to be seen. [carbsG] are the meal carbs.
 */
data class SplitPlan(
    val madeAt: Long,
    val type: MealType,
    val totalU: Double,
    val firstU: Double,
    val carbsG: Double = 0.0,
    /** When the family was told "the rest goes in 1 minute" (null: not told yet). */
    val warnAt: Long? = null,
    /** The units named in that notice: what is given then is never more. */
    val warnU: Double = 0.0,
    /** Units given early by the fast rise rule (0: none). The early part is given once per meal. */
    val earlyU: Double = 0.0,
) {

    /** The most the rest may be: the plan's rest, but never over [SplitBolusEngine.MAX_REST_U] or half of the dose. */
    val restU: Double
        get() = minOf(totalU - firstU, SplitBolusEngine.MAX_REST_U, totalU * SplitBolusEngine.MAX_REST_SHARE).coerceAtLeast(0.0)
}

/** What to do with the rest now. */
sealed class SplitDecision {

    /** Not yet: check again later. [why] for the log and the screen. */
    data class Wait(val why: SplitWait) : SplitDecision()

    /** Give [units] now (the rest minus every other bolus given since the meal). */
    data class Give(val units: Double) : SplitDecision()

    /** Fast rise rule: give [units] (half of the rest) now; the plan stays and the later rule may give the remainder. */
    data class GiveEarly(val units: Double) : SplitDecision()

    /** Nothing more to give: the loop's SMB or a bolus by hand covered the rest. */
    data object Covered : SplitDecision()

    /** The rest is dropped: the food was not seen in time. The family gets a notice. */
    data object Dropped : SplitDecision()
}

enum class SplitWait { TOO_EARLY, LOW, FALLING, NO_FOOD_SEEN, AFTER_LOW, NO_LOOP, LOOP_PREDICTS_LOW }

/**
 * What the loop and the recent glucose say before a rest may go. [lowestPredictionMgdl] is the lower of the loop's
 * eventual glucose and its insulin-only line for the next 90 minutes, from a loop run of the last 15 minutes (null: no
 * such run). [lowInLast45Min] is true when the sensor was under 3.9 mmol/L in the last 45 minutes.
 */
data class SplitLoopState(val lowestPredictionMgdl: Double?, val lowInLast45Min: Boolean)

/**
 * The learner's split meal bolus rule. This file only decides; `LearnerPlugin` gives the insulin through the command
 * queue, OFF by default, after the family confirms. It goes to the child only after the bench.
 *
 * - The dose is carbs / CR minus the bolus insulin still active. The basal part of IOB is never added: a loop that cut
 *   the basal before the meal (negative basal IOB) must not make the meal bolus bigger.
 * - FAST meal: the whole bolus now, no split. NORMAL: 60 % now; SLOW: 50 % now.
 * - The rest is checked from 20 minutes after the meal, every minute.
 * - It is given only when the food is seen: the glucose is at [MIN_GIVE_MGDL] (7.0 mmol/L) or more and rose by at
 *   least [RISE_MGDL] (0.5 mmol/L) in 15 minutes (user 13.12: 7.0, not 5.5; on 60 days of history fewer rests went to
 *   meals that did not go high).
 * - Never under 4.5 mmol/L, never while the glucose falls, never within 45 minutes after a low, never when the loop
 *   predicts under [LOOP_LOW_MGDL] (5.0 mmol/L) and never without a recent loop run.
 * - What is given is the rest minus EVERY other bolus since the meal: the loop's SMB and a bolus given by hand.
 *   Under [MIN_BOLUS_U] -> covered, nothing given.
 * - Not seen by 90 minutes (SLOW: 180) -> the rest is dropped and the family gets a notice.
 * - The rest is never over [MAX_REST_U] (1 U) and never over half of the dose.
 * - Before the rest goes the family gets a notice with a cancel button; the rest goes a minute later ([readyToGive]).
 * - Fast rise rule (its own switch, OFF by default, user 13.12): from 10 to 20 minutes after the meal, glucose at
 *   7.0 or more and up by [FAST_STEP_MGDL] (0.3 mmol/L) or more in each of the last two 5 minute steps -> half of the rest
 *   goes now (after the same notice), once per meal; the usual rule may give the remainder from 20 minutes. All guards
 *   above apply. On 60 days of history it gave rests after more meals, but lows after a rest went from 5 of 28 to 9 of
 *   34 meals: that is why it is off by default.
 * - For 3 hours after the meal: glucose under 4.5 mmol/L and falling 0.5 in 15 minutes -> a waiting rest is cancelled
 *   and the family gets an urgent notice that carbs may be needed ([fallsAfterMeal]). On 60 days of history this rule
 *   fired after 58 of 107 meals, 39 of them went under 3.9 later (with the bigger real meal boluses).
 */
object SplitBolusEngine {

    const val CHECK_FROM_MS = 20 * 60_000L
    const val FAST_FROM_MS = 10 * 60_000L
    const val FAST_STEP_MGDL = 5.4
    const val NORMAL_LIMIT_MS = 90 * 60_000L
    const val SLOW_LIMIT_MS = 180 * 60_000L
    const val LOW_MGDL = 81.0
    const val MIN_GIVE_MGDL = 126.0
    const val RISE_MGDL = 9.0
    const val LOOP_LOW_MGDL = 90.0
    const val MIN_BOLUS_U = 0.05
    const val MAX_REST_U = 1.0
    const val MAX_REST_SHARE = 0.5
    const val WARN_MS = 55_000L
    const val WARN_STALE_MS = 5 * 60_000L
    const val FALL_WATCH_MS = 3 * 60 * 60_000L
    const val FALL_RATE_MGDL = -9.0

    fun firstShare(type: MealType) = when (type) {
        MealType.FAST   -> 1.0
        MealType.NORMAL -> 0.6
        MealType.SLOW   -> 0.5
    }

    /**
     * The meal dose: carbs / CR minus the bolus IOB, never below 0. Only the BOLUS IOB is taken: the basal IOB is not a
     * parameter on purpose (see the class note).
     */
    fun dose(carbsG: Double, crGramsPerUnit: Double, bolusIobU: Double, stepU: Double): Double {
        if (crGramsPerUnit <= 0.0 || carbsG <= 0.0) return 0.0
        val u = (carbsG / crGramsPerUnit - bolusIobU.coerceAtLeast(0.0)).coerceAtLeast(0.0)
        return if (stepU <= 0) u else Math.round(u / stepU) * stepU
    }

    /** The plan for a meal bolus of [totalU] given at [now], rounded down to the pump step [stepU]. */
    fun plan(now: Long, type: MealType, totalU: Double, stepU: Double): SplitPlan {
        val first = floorTo(totalU * firstShare(type), stepU)
        return SplitPlan(now, type, totalU, first)
    }

    /**
     * The decision at [now]. [bgMgdl] is the last smoothed sensor glucose, [delta15Mgdl] its change over the last
     * 15 minutes, [otherBolusU] every bolus given since the meal except the first part (SMB and by hand), [loop] the
     * loop's prediction and the recent low. [fastOn] is the fast rise switch, [steps5Mgdl] the change of the last and the
     * one before last 5 minute steps (null: not known).
     */
    fun decide(
        now: Long, plan: SplitPlan, bgMgdl: Double?, delta15Mgdl: Double?, otherBolusU: Double, loop: SplitLoopState, stepU: Double,
        fastOn: Boolean = false, steps5Mgdl: Pair<Double, Double>? = null,
    ): SplitDecision {
        // The early half counts even when its record is not in the history yet (user 13.12): never given twice.
        val rest = floorTo(plan.restU - maxOf(otherBolusU.coerceAtLeast(0.0), plan.earlyU), stepU)
        if (rest < MIN_BOLUS_U) return SplitDecision.Covered
        val age = now - plan.madeAt
        val limit = if (plan.type == MealType.SLOW) SLOW_LIMIT_MS else NORMAL_LIMIT_MS
        if (age > limit) return SplitDecision.Dropped
        val early = age < CHECK_FROM_MS
        if (early && (!fastOn || plan.earlyU > 0.0 || age < FAST_FROM_MS)) return SplitDecision.Wait(SplitWait.TOO_EARLY)
        if (bgMgdl == null || bgMgdl < LOW_MGDL) return SplitDecision.Wait(SplitWait.LOW)
        if (delta15Mgdl == null || delta15Mgdl < 0) return SplitDecision.Wait(SplitWait.FALLING)
        if (loop.lowInLast45Min) return SplitDecision.Wait(SplitWait.AFTER_LOW)
        val predicted = loop.lowestPredictionMgdl ?: return SplitDecision.Wait(SplitWait.NO_LOOP)
        if (predicted < LOOP_LOW_MGDL) return SplitDecision.Wait(SplitWait.LOOP_PREDICTS_LOW)
        if (early) {
            val fast = bgMgdl >= MIN_GIVE_MGDL && steps5Mgdl != null && steps5Mgdl.first >= FAST_STEP_MGDL && steps5Mgdl.second >= FAST_STEP_MGDL
            val half = floorTo(rest / 2.0, stepU)
            return if (fast && half >= MIN_BOLUS_U) SplitDecision.GiveEarly(half) else SplitDecision.Wait(SplitWait.TOO_EARLY)
        }
        val seen = bgMgdl >= MIN_GIVE_MGDL && delta15Mgdl >= RISE_MGDL
        return if (seen) SplitDecision.Give(rest) else SplitDecision.Wait(SplitWait.NO_FOOD_SEEN)
    }

    /**
     * True when the rest may go now: the family was told at least [WARN_MS] ago, and not so long ago that the notice is
     * stale ([WARN_STALE_MS]; then they are told again).
     */
    fun readyToGive(plan: SplitPlan, now: Long): Boolean = plan.warnAt != null && now - plan.warnAt in WARN_MS..WARN_STALE_MS

    /** True when a notice "the rest goes in 1 minute" must be posted (again). */
    fun mustWarn(plan: SplitPlan, now: Long): Boolean = plan.warnAt == null || now - plan.warnAt > WARN_STALE_MS

    /** Glucose under 4.5 mmol/L and falling 0.5 mmol/L or more in 15 minutes, within 3 hours after the meal. */
    fun fallsAfterMeal(now: Long, madeAt: Long, bgMgdl: Double?, delta15Mgdl: Double?): Boolean =
        now - madeAt in 0..FALL_WATCH_MS && bgMgdl != null && delta15Mgdl != null && bgMgdl < LOW_MGDL && delta15Mgdl <= FALL_RATE_MGDL

    /**
     * The boluses given since the meal, except the first part: of the boluses from a minute before [madeAt] (time,
     * units), the one that matches the first part (within 5 minutes and 0.05 U) is left out once; all others count.
     * A first part that was not delivered in full does not match and so counts as "other": the rest gets SMALLER,
     * never bigger.
     */
    fun otherBoluses(boluses: List<Pair<Long, Double>>, madeAt: Long, firstU: Double): Double {
        val since = boluses.filter { it.first >= madeAt - 60_000L }
        val first = since
            .filter { abs(it.first - madeAt) <= 5 * 60_000L && abs(it.second - firstU) <= 0.05 + 1e-9 }
            .minByOrNull { abs(it.first - madeAt) }
        var skipped = false
        return since.sumOf { b -> if (!skipped && b == first) 0.0.also { skipped = true } else b.second }
    }

    private fun floorTo(u: Double, step: Double): Double = if (step <= 0) u else floor(u / step + 1e-9) * step
}
