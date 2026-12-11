package app.aaps.plugins.learner

/**
 * The AIMI protections of AutoISF and the text they write into the loop's reason (see `guard/AimiGuards.kt` and
 * `DetermineBasalAutoISF`). A reason holds the text only when the protection really changed the dose.
 */
enum class GuardKind(val marker: String) {
    CALM_AFTER_LOW("Calm after low"),
    CALM_AFTER_MEAL("Calm after meal"),
    STACKING_BRAKE("Stacking brake"),
    BASAL_STOP("Basal stop at IOB"),
}

/** One protection over the report days: how many times it acted (episodes) and after how many glucose went under 70. */
data class GuardStat(val kind: GuardKind, val episodes: Int, val lowsAfter: Int)

/**
 * The protection report (user 12.12, "Protection vs Correction"): for each protection, how often it acted and whether a
 * low followed within 3 h. Report only. It shows whether a protection is in time; it does not prove it helped.
 */
object GuardReportEngine {

    const val DAYS = 7
    const val LOW_MGDL = 70.0
    const val AFTER_MS = 3 * 3_600_000L

    /** Loop runs closer than this belong to one episode. */
    const val GAP_MS = 30 * 60_000L

    /** [results]: time and reason text of each loop run, any order. */
    fun stats(results: List<Pair<Long, String>>, steps: List<LearnerStep>): List<GuardStat> {
        val sorted = results.sortedBy { it.first }
        val lows = steps.filter { (it.bgMgdl ?: Double.MAX_VALUE) < LOW_MGDL }.map { it.time }
        return GuardKind.entries.map { kind ->
            val times = sorted.filter { it.second.contains(kind.marker) }.map { it.first }
            val episodes = episodes(times)
            GuardStat(kind, episodes.size, episodes.count { (_, end) -> lows.any { it > end && it <= end + AFTER_MS } })
        }
    }

    /** Start and end of each run of times closer than [GAP_MS]. */
    fun episodes(times: List<Long>): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        for (t in times) {
            val last = out.lastOrNull()
            if (last != null && t - last.second <= GAP_MS) out[out.size - 1] = last.first to t else out += t to t
        }
        return out
    }
}
