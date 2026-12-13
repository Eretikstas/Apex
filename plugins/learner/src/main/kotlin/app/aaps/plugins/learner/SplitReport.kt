package app.aaps.plugins.learner

import kotlin.math.abs

/** How a split meal ended. */
enum class SplitEnd { WAITING, FULL, GIVEN, COVERED, DROPPED, CANCELLED, FELL }

/**
 * One split meal in the learner's log: when, what was eaten, what was given. [restU] is the rest that was really given
 * (0 when none), [fallWarnedAt] the time of the "glucose falls after the meal" notice (null: none).
 */
data class SplitMeal(
    val madeAt: Long,
    val type: MealType,
    val carbsG: Double,
    val totalU: Double,
    val firstU: Double,
    val restU: Double = 0.0,
    val restAt: Long? = null,
    val end: SplitEnd = SplitEnd.WAITING,
    val fallWarnedAt: Long? = null,
)

/** A meal of the log with the glucose after it (mg/dL; null: no sensor value or not that late yet). */
data class SplitOutcome(val meal: SplitMeal, val bg2hMgdl: Double?, val bg4hMgdl: Double?, val minMgdl: Double?, val maxMgdl: Double?)

/** The part of the day a meal is in, by the local hour. */
enum class DayPart { MORNING, DAY, EVENING, NIGHT }

/**
 * A proposal for the first share of [type] meals ([part] null: all day). [lowPct] of [meals] meals went under 3.9 mmol/L
 * within 4 hours, [highPct] over 10.0. Only shown: the family changes nothing by it.
 */
data class ShareProposal(val part: DayPart?, val type: MealType, val from: Double, val to: Double, val meals: Int, val lowPct: Int, val highPct: Int)

/**
 * The split meal report: the outcome of each meal and the share proposals. Report only, nothing is changed.
 *
 * - A meal counts when 4 hours have passed and the sensor has values for them.
 * - At least [MIN_MEALS] meals of one type (all day, or in one part of the day).
 * - A low (under 3.9) after [LOW_SHARE] (25 %) or more of them -> the first share 10 % lower (not under 30 %).
 * - Otherwise over 10.0 after [HIGH_SHARE] (50 %) or more and a low after less than [CALM_LOW_SHARE] (10 %) ->
 *   the first share 10 % higher (not over 80 %).
 * - FAST meals have no split and get no proposal.
 */
object SplitReport {

    const val MIN_MEALS = 5
    const val LOW_SHARE = 0.25
    const val HIGH_SHARE = 0.5
    const val CALM_LOW_SHARE = 0.1
    const val STEP_SHARE = 0.1
    const val MIN_SHARE = 0.3
    const val MAX_SHARE = 0.8
    const val LOW_MGDL = 70.0
    const val HIGH_MGDL = 180.0
    const val LOG_MAX = 200
    const val LOG_KEEP_MS = 60L * 24 * 60 * 60_000L

    fun partOf(hour: Int): DayPart = when (hour) {
        in 5..10  -> DayPart.MORNING
        in 11..16 -> DayPart.DAY
        in 17..22 -> DayPart.EVENING
        else      -> DayPart.NIGHT
    }

    /** The outcome of [meal] from the sensor values (time, mg/dL) of the 4 hours after it, at [now]. */
    fun outcome(meal: SplitMeal, glucose: List<Pair<Long, Double>>, now: Long): SplitOutcome {
        fun at(ms: Long): Double? =
            if (now < meal.madeAt + ms) null
            else glucose.filter { abs(it.first - meal.madeAt - ms) <= 10 * 60_000L }.minByOrNull { abs(it.first - meal.madeAt - ms) }?.second
        val inside = glucose.filter { it.first in meal.madeAt..meal.madeAt + FOUR_HOURS_MS }.map { it.second }
        val done = now >= meal.madeAt + FOUR_HOURS_MS && inside.isNotEmpty()
        return SplitOutcome(meal, at(2 * 60 * 60_000L), at(FOUR_HOURS_MS), if (done) inside.min() else null, if (done) inside.max() else null)
    }

    /** The share proposals from [outcomes]; [hourOf] gives the local hour of a time. */
    fun proposals(outcomes: List<SplitOutcome>, hourOf: (Long) -> Int): List<ShareProposal> {
        val done = outcomes.filter { it.minMgdl != null && it.maxMgdl != null && it.meal.type != MealType.FAST }
        val out = mutableListOf<ShareProposal>()
        for (type in listOf(MealType.NORMAL, MealType.SLOW)) {
            val ofType = done.filter { it.meal.type == type }
            proposal(null, type, ofType)?.let { out += it }
            for (part in DayPart.entries) proposal(part, type, ofType.filter { partOf(hourOf(it.meal.madeAt)) == part })?.let { out += it }
        }
        return out
    }

    /** The log with [meal] put in (a meal with the same time is replaced), old meals and too many meals left out. */
    fun upsert(log: List<SplitMeal>, meal: SplitMeal, now: Long): List<SplitMeal> =
        (log.filter { it.madeAt != meal.madeAt } + meal).filter { now - it.madeAt <= LOG_KEEP_MS }.sortedBy { it.madeAt }.takeLast(LOG_MAX)

    private fun proposal(part: DayPart?, type: MealType, list: List<SplitOutcome>): ShareProposal? {
        if (list.size < MIN_MEALS) return null
        val low = list.count { it.minMgdl!! < LOW_MGDL }.toDouble() / list.size
        val high = list.count { it.maxMgdl!! > HIGH_MGDL }.toDouble() / list.size
        val from = SplitBolusEngine.firstShare(type)
        val to = when {
            low >= LOW_SHARE                         -> (from - STEP_SHARE).coerceAtLeast(MIN_SHARE)
            high >= HIGH_SHARE && low < CALM_LOW_SHARE -> (from + STEP_SHARE).coerceAtMost(MAX_SHARE)
            else                                     -> return null
        }
        return ShareProposal(part, type, from, to, list.size, Math.round(low * 100).toInt(), Math.round(high * 100).toInt())
    }

    private const val FOUR_HOURS_MS = 4 * 60 * 60_000L
}
