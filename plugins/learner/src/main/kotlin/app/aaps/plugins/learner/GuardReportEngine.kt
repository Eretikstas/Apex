package app.aaps.plugins.learner

/**
 * The AIMI protections of AutoISF and the text they write into the loop's reason (see `guard/AimiGuards.kt` and
 * `DetermineBasalAutoISF`). A reason holds the text only when the protection really changed the dose.
 */
enum class GuardKind(val protection: Boolean, vararg val markers: String) {
    CALM_AFTER_LOW(true, "Calm after low"),
    CALM_AFTER_MEAL(true, "Calm after meal"),
    STACKING_BRAKE(true, "Stacking brake"),
    BASAL_STOP(true, "Basal stop at IOB"),
    // Boosts and the rules between them (guard/BoostPolicy.kt): the interaction controller.
    NGR_BOOST(false, "NGR basal", "NGR SMB", "NGR max IOB"),
    BOOSTS_OFF(false, "Boosts off"),
    BASAL_CEILING(false, "Basal ceiling");

    fun foundIn(reason: String): Boolean = markers.any { reason.contains(it) }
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
            val times = sorted.filter { kind.foundIn(it.second) }.map { it.first }
            val episodes = episodes(times)
            GuardStat(kind, episodes.size, episodes.count { (_, end) -> lows.any { it > end && it <= end + AFTER_MS } })
        }
    }

    /**
     * The interaction controller: loop runs where a protection and a boost both acted. The rules in
     * `guard/BoostPolicy.kt` should keep this at 0; any other number is a bug to report.
     */
    fun conflicts(results: List<Pair<Long, String>>): Int =
        results.count { (_, reason) -> GuardKind.NGR_BOOST.foundIn(reason) && GuardKind.entries.any { it.protection && it.foundIn(reason) } }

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
