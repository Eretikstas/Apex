package app.aaps.plugins.learner

import app.aaps.core.objects.wizard.DynamicCr
import kotlin.math.abs

/**
 * Our addition (docs/OUR_CHANGES.md, user 12.12): the CR multipliers of the dynamic CR (`DynamicCr`), one for each
 * part of the day, from the CR card.
 *
 * - The aim of a part of the day: the median of real CR / CR in effect then over its clean meals, only when the
 *   learner's own check agrees (enough meals, confirmed on the newer meals, no drift, not low confidence), inside
 *   `DynamicCr.MIN` .. `DynamicCr.MAX`.
 * - A stronger CR (aim below 1, more insulin) only when [allowStronger] and the part of the day does not often end in
 *   a low ([CrCardEngine.MAX_LOW_SHARE_FOR_STRONGER]); otherwise the aim is at most 1.0.
 * - The multiplier moves to the aim by at most [STEP] and only every [GAP_MS]; with no aim it stays.
 * - A multiplier learned against another profile CR (the CR was changed in the profile since) starts again from 1.0.
 */
/** Why the multiplier of a part of the day is where it is (user 13.12: shown on the learner screen). */
enum class CrLiveWhy { FEW_MEALS, NOT_CONFIRMED, DRIFT, LOW_CONFIDENCE, STRONGER_OFF, MANY_LOWS, AT_AIM, WAITING, MOVING }

object DynamicCrEngine {

    const val STEP = 0.05
    const val GAP_MS = 3 * 24 * 3_600_000L

    /** The aim of one part of the day, null when the learner does not know it well enough. */
    fun aim(group: CrGroup, allowStronger: Boolean): Double? {
        val ratio = group.ratio ?: return null
        val check = group.check
        if (group.meals < CrCardEngine.MIN_MEALS || check.confirmed != true || check.drift || check.confidence == Confidence.LOW) return null
        var aim = ratio.coerceIn(DynamicCr.MIN, DynamicCr.MAX)
        val lowShare = if (group.meals > 0) group.lowMeals.toDouble() / group.meals else 0.0
        if (aim < 1.0 && (!allowStronger || lowShare >= CrCardEngine.MAX_LOW_SHARE_FOR_STRONGER)) aim = 1.0
        return aim
    }

    /**
     * Why the multiplier of [group]'s part of the day stands at [current]: the first rule of [aim] that stops it, or
     * where it is on its way to the aim ([changedAt]: when a multiplier last moved).
     */
    fun why(group: CrGroup?, allowStronger: Boolean, current: Double, changedAt: Long, now: Long): CrLiveWhy {
        if (group?.ratio == null || group.meals < CrCardEngine.MIN_MEALS) return CrLiveWhy.FEW_MEALS
        val check = group.check
        if (check.confirmed != true) return CrLiveWhy.NOT_CONFIRMED
        if (check.drift) return CrLiveWhy.DRIFT
        if (check.confidence == Confidence.LOW) return CrLiveWhy.LOW_CONFIDENCE
        val ratio = group.ratio.coerceIn(DynamicCr.MIN, DynamicCr.MAX)
        if (ratio < 1.0 && !allowStronger && current >= 1.0 - 1e-9) return CrLiveWhy.STRONGER_OFF
        if (ratio < 1.0 && group.lowMeals.toDouble() / group.meals >= CrCardEngine.MAX_LOW_SHARE_FOR_STRONGER && current >= 1.0 - 1e-9) return CrLiveWhy.MANY_LOWS
        val aim = aim(group, allowStronger) ?: return CrLiveWhy.NOT_CONFIRMED
        if (abs(aim - current) < 0.005) return CrLiveWhy.AT_AIM
        return if (now - changedAt < GAP_MS) CrLiveWhy.WAITING else CrLiveWhy.MOVING
    }

    /** The result: the new hourly values, and whether a multiplier moved (then the gap starts again). */
    class Update(val hourly: DynamicCr.Hourly, val moved: Boolean)

    /**
     * @param baseCr the profile CR the loop uses now for each hour (with the running percentage)
     * @param changedAt when a multiplier last moved
     */
    fun update(previous: DynamicCr.Hourly?, groups: List<CrGroup>, baseCr: DoubleArray, changedAt: Long, now: Long, allowStronger: Boolean): Update {
        val multipliers = DoubleArray(24) { 1.0 }
        val mayMove = now - changedAt >= GAP_MS
        var moved = false
        for (slot in CrSlot.entries) {
            // One multiplier for the whole part of the day; any hour with another profile CR: from 1.0 again.
            val same = previous != null && slot.hours.all { h -> baseCr[h] > 0.0 && abs(baseCr[h] / previous.baseCr[h] - 1.0) <= DynamicCr.BASE_TOLERANCE }
            val current = if (same) previous!!.multipliers[slot.hours.first()] else 1.0
            val aim = groups.firstOrNull { it.slot == slot }?.let { aim(it, allowStronger) }
            var next = current
            if (aim != null && mayMove && abs(aim - current) >= 0.005) {
                next = if (aim > current) minOf(aim, current + STEP) else maxOf(aim, current - STEP)
                moved = true
            }
            // Without the stronger switch a multiplier under 1 learned before goes back to 1 at once.
            if (next < 1.0 && !allowStronger) {
                next = 1.0
                moved = moved || current != 1.0
            }
            next = next.coerceIn(DynamicCr.MIN, DynamicCr.MAX)
            slot.hours.forEach { multipliers[it] = next }
        }
        return Update(DynamicCr.Hourly(multipliers, baseCr.copyOf()), moved)
    }
}
