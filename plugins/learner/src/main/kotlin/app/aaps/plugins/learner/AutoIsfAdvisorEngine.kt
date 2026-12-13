package app.aaps.plugins.learner

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * SMB given at the same size on [RiseBurstEngine.MIN_REPEATS] or more loop runs in a row while glucose rose fast. Our
 * port of the AIMI `RiseCeilingGuard` idea as a report: the loop sends its ceiling again and again before the first dose
 * can show. [lowAfter]: glucose went under 3.9 mmol/L in the 3 h after the last one.
 */
data class RiseBurst(val start: Long, val runs: Int, val units: Double, val lowAfter: Boolean)

/** The burst report: the bursts, and for the same fast rise the other SMB runs and how often a low came after them. */
data class RiseBurstReport(val bursts: List<RiseBurst>, val otherRuns: Int, val otherLowAfter: Int) {

    val burstLowPct: Double? get() = if (bursts.isEmpty()) null else bursts.count { it.lowAfter } * 100.0 / bursts.size
    val otherLowPct: Double? get() = if (otherRuns == 0) null else otherLowAfter * 100.0 / otherRuns
}

/**
 * Our port of AIMI `smb/RiseCeilingGuard` as a report only (docs/OUR_CHANGES.md, user 13.12). It never holds a bolus.
 *
 * AIMI found (12451 runs, 6 bad episodes, thresholds chosen after seeing the data) that a bolus at the ceiling on 3 runs
 * in a row during a rise of 8 mg/dL per 5 min or more was followed by a low far more often than other runs of the same
 * rise. AutoISF has no single "ceiling" value in the history, so here a burst is SMB of the same size (within
 * [SAME_SIZE_U]) on runs in a row: in AutoISF that is the size where the SMB limit cut the dose.
 */
object RiseBurstEngine {

    const val MIN_REPEATS = 3
    const val MIN_RISE_MGDL_PER_5MIN = 8.0
    private const val SAME_SIZE_U = 0.05
    private const val MIN_SMB_U = 0.1
    private const val MAX_GAP_MS = 15 * 60_000L
    private const val LOW_MGDL = 70.0
    private const val AFTER_MS = 3 * 3_600_000L
    private const val STEP_MS = 5 * 60_000L

    fun report(runs: List<ApsRun>, steps: List<LearnerStep>): RiseBurstReport {
        val first = steps.firstOrNull()?.time ?: return RiseBurstReport(emptyList(), 0, 0)
        fun index(t: Long): Int? = ((t - first) / STEP_MS).toInt().takeIf { it in steps.indices }
        fun rise(t: Long): Double? {
            val k = index(t) ?: return null
            if (k < 1) return null
            val a = steps[k].bgMgdl ?: return null
            val b = steps[k - 1].bgMgdl ?: return null
            return a - b
        }
        fun lowAfter(t: Long): Boolean {
            val k = index(t) ?: return false
            val end = min(steps.size - 1, k + (AFTER_MS / STEP_MS).toInt())
            return (k..end).any { (steps[it].bgMgdl ?: 999.0) < LOW_MGDL }
        }
        val smb = runs.filter { it.smbU >= MIN_SMB_U }.sortedBy { it.time }
        val bursts = ArrayList<RiseBurst>()
        val inBurst = HashSet<Long>()
        var i = 0
        while (i < smb.size) {
            var j = i
            while (j + 1 < smb.size && smb[j + 1].time - smb[j].time <= MAX_GAP_MS && abs(smb[j + 1].smbU - smb[i].smbU) <= SAME_SIZE_U) j++
            val n = j - i + 1
            if (n >= MIN_REPEATS) {
                // The burst counts from the run where the count reached the minimum, if glucose rose fast there.
                val at = smb[i + MIN_REPEATS - 1]
                val r = rise(at.time)
                if (r != null && r >= MIN_RISE_MGDL_PER_5MIN) {
                    bursts += RiseBurst(smb[i].time, n, (i..j).sumOf { smb[it].smbU }, lowAfter(smb[j].time))
                    (i..j).forEach { inBurst += smb[it].time }
                }
            }
            i = j + 1
        }
        val other = smb.filter { it.time !in inBurst && (rise(it.time) ?: 0.0) >= MIN_RISE_MGDL_PER_5MIN }
        return RiseBurstReport(bursts, other.size, other.count { lowAfter(it.time) })
    }
}

/** The AutoISF settings the advisor looks at, as they are now. */
data class AutoIsfSettings(
    val smbDeliveryRatio: Double,
    val smbMaxRangeExtension: Double,
    val maxSmbMinutes: Int,
    val uamMaxSmbMinutes: Int,
    val iobThresholdPct: Int,
    val autoIsfMax: Double,
)

enum class AutoIsfSetting { SMB_DELIVERY_RATIO, SMB_MAX_RANGE_EXTENSION, MAX_SMB_MINUTES, UAM_MAX_SMB_MINUTES, IOB_THRESHOLD, AUTOISF_MAX }

/** Why a proposal is made. */
enum class AdviceWhy { LOWS_WITH_SMB, SMB_BURSTS, HIGHS_FEW_LOWS }

/** One proposal: [setting] from [now] to [to]. Shown only; the family changes the setting by hand if they agree. */
data class AutoIsfAdvice(val setting: AutoIsfSetting, val now: Double, val to: Double, val why: AdviceWhy) {

    val lower: Boolean get() = to < now
}

/** What the advisor looked at, for the card. */
data class AutoIsfAdvisorCard(
    val below70Pct: Double,
    val above180Pct: Double,
    val lows: Int,
    val smbLows: Int,
    val bursts: RiseBurstReport,
    val advice: List<AutoIsfAdvice>,
)

/**
 * The AIMI advisor idea mapped to AutoISF settings (docs/OUR_CHANGES.md, user 13.12). Text only: nothing is changed.
 *
 * Like the AIMI advisor it works both ways, and it takes small steps:
 * - Lows (time under 3.9 over [LOW_PCT] %) with SMB before most of them ([SMB_SHARE]) or SMB bursts that ended in a low
 *   -> less SMB: delivery ratio -0.1 (not under 0.3), SMB minutes -15 (not under 30), range extension -0.5 (not under 1),
 *   IOB threshold -15 % (not under 60), AutoISF max -0.2 (not under 1.2).
 * - Many highs (over 10.0 more than [HIGH_PCT] %) and few lows (under [LOW_PCT] %) -> a little more SMB: delivery ratio
 *   +0.1 (not over 0.7), SMB minutes +15 (not over 60). More insulin, so only shown, and only when lows are few.
 */
object AutoIsfAdvisorEngine {

    const val DAYS = 7
    const val LOW_PCT = 4.0
    const val HIGH_PCT = 25.0
    const val SMB_SHARE = 0.4
    private const val MIN_LOWS = 3
    private const val MIN_BURSTS = 3
    private const val BURST_LOW_PCT = 50.0

    fun card(steps: List<LearnerStep>, hypos: List<HypoEvent>, bursts: RiseBurstReport, s: AutoIsfSettings): AutoIsfAdvisorCard {
        val bg = steps.mapNotNull { it.bgMgdl }
        val below = if (bg.isEmpty()) 0.0 else bg.count { it < 70.0 } * 100.0 / bg.size
        val above = if (bg.isEmpty()) 0.0 else bg.count { it > 180.0 } * 100.0 / bg.size
        val smbLows = hypos.count { it.cause == HypoCause.SMB }
        val advice = ArrayList<AutoIsfAdvice>()
        val smbLowsMany = hypos.size >= MIN_LOWS && smbLows >= hypos.size * SMB_SHARE
        val burstsBad = bursts.bursts.size >= MIN_BURSTS && (bursts.burstLowPct ?: 0.0) >= BURST_LOW_PCT
        if (bg.isNotEmpty() && below > LOW_PCT && (smbLowsMany || burstsBad)) {
            val why = if (smbLowsMany) AdviceWhy.LOWS_WITH_SMB else AdviceWhy.SMB_BURSTS
            if (s.smbDeliveryRatio > 0.3 + 1e-9) advice += AutoIsfAdvice(AutoIsfSetting.SMB_DELIVERY_RATIO, s.smbDeliveryRatio, max(0.3, s.smbDeliveryRatio - 0.1), why)
            if (s.maxSmbMinutes > 30) advice += AutoIsfAdvice(AutoIsfSetting.MAX_SMB_MINUTES, s.maxSmbMinutes.toDouble(), max(30, s.maxSmbMinutes - 15).toDouble(), why)
            if (s.uamMaxSmbMinutes > 30) advice += AutoIsfAdvice(AutoIsfSetting.UAM_MAX_SMB_MINUTES, s.uamMaxSmbMinutes.toDouble(), max(30, s.uamMaxSmbMinutes - 15).toDouble(), why)
            if (s.smbMaxRangeExtension > 1.0 + 1e-9) advice += AutoIsfAdvice(AutoIsfSetting.SMB_MAX_RANGE_EXTENSION, s.smbMaxRangeExtension, max(1.0, s.smbMaxRangeExtension - 0.5), why)
            if (s.iobThresholdPct > 60) advice += AutoIsfAdvice(AutoIsfSetting.IOB_THRESHOLD, s.iobThresholdPct.toDouble(), max(60, s.iobThresholdPct - 15).toDouble(), why)
            if (s.autoIsfMax > 1.2 + 1e-9) advice += AutoIsfAdvice(AutoIsfSetting.AUTOISF_MAX, s.autoIsfMax, max(1.2, s.autoIsfMax - 0.2), why)
        } else if (bg.isNotEmpty() && above > HIGH_PCT && below < LOW_PCT) {
            val why = AdviceWhy.HIGHS_FEW_LOWS
            if (s.smbDeliveryRatio < 0.7 - 1e-9) advice += AutoIsfAdvice(AutoIsfSetting.SMB_DELIVERY_RATIO, s.smbDeliveryRatio, min(0.7, s.smbDeliveryRatio + 0.1), why)
            if (s.maxSmbMinutes < 60) advice += AutoIsfAdvice(AutoIsfSetting.MAX_SMB_MINUTES, s.maxSmbMinutes.toDouble(), min(60, s.maxSmbMinutes + 15).toDouble(), why)
        }
        return AutoIsfAdvisorCard(below, above, hypos.size, smbLows, bursts, advice)
    }
}
