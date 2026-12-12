package app.aaps.plugins.learner

import kotlin.math.abs

/**
 * One loop run, as the learner reads it back: time, reason text, what it asked the pump for (SMB, temp basal) and the
 * glucose it predicted 30 minutes ahead (median of its prediction curves at that time), mg/dL.
 */
data class ApsRun(
    val time: Long,
    val reason: String,
    val smbU: Double = 0.0,
    val tempRequested: Boolean = false,
    val rate: Double = 0.0,
    val durationMin: Int = 0,
    val predicted30Mgdl: Double? = null,
    /** The ISF the loop really used in this run (AutoISF / autosens in it), mg/dL per U, null when not stored. */
    val variableSensMgdl: Double? = null,
)

/** A temp basal as the pump history has it. [rate] is U/h when [absolute], else percent. */
data class TbrRecord(val time: Long, val durationMs: Long, val rate: Double, val absolute: Boolean)

/** A bolus as the pump history has it. */
data class BolusRecord(val time: Long, val amountU: Double, val smb: Boolean)

// ---------------------------------------------------------------------------------------------------------------------

/** Glucose numbers of a few days, for the change audit. */
data class AuditWindow(val inRangePct: Double, val lowPct: Double, val highPct: Double, val readings: Int)

enum class AuditVerdict { WAIT, BETTER, SAME, WORSE }

/** The audit of one applied change: [before] and [after] are the same number of days around it. */
data class ChangeAudit(val entry: JournalEntry, val before: AuditWindow?, val after: AuditWindow?, val daysAfter: Double, val verdict: AuditVerdict)

/**
 * Change audit (user 12.12): after a change the learner made, the days after are compared with the days before.
 * Report only; when it got worse the learner says so and the journal's undo is one tap away. Nothing is undone by itself.
 *
 * Worse: time under 3.9 up by 1 point or more, or time in range down by 5 points or more. Better: time in range up by
 * 3 points or more and time under 3.9 not up by more than 0.5 point. A verdict needs [MIN_DAYS] days after the change.
 */
object ChangeAuditEngine {

    const val DAYS = 5
    const val MIN_DAYS = 3.0
    const val MAX_AGE_DAYS = 30
    private const val LOW = 70.0
    private const val HIGH = 180.0
    private const val MIN_READINGS = 288

    val AUDITED = setOf(JournalKind.BASAL, JournalKind.PCT, JournalKind.DURA, JournalKind.CR, JournalKind.PEAK_DIA)

    /** The last applied change that may be audited, or null. */
    fun lastChange(journal: List<JournalEntry>, now: Long): JournalEntry? =
        journal.filter { it.kind in AUDITED && !it.undone && now - it.at <= MAX_AGE_DAYS * 86_400_000L && it.at <= now }.maxByOrNull { it.at }

    fun audit(entry: JournalEntry, steps: List<LearnerStep>, now: Long): ChangeAudit {
        val day = 86_400_000L
        val end = minOf(now, entry.at + DAYS * day)
        val daysAfter = (end - entry.at) / day.toDouble()
        val before = window(steps.filter { it.time >= entry.at - (end - entry.at) && it.time < entry.at })
        val after = window(steps.filter { it.time >= entry.at && it.time < end })
        val verdict = when {
            daysAfter < MIN_DAYS || before == null || after == null                                  -> AuditVerdict.WAIT
            after.lowPct >= before.lowPct + 1.0 || after.inRangePct <= before.inRangePct - 5.0       -> AuditVerdict.WORSE
            after.inRangePct >= before.inRangePct + 3.0 && after.lowPct <= before.lowPct + 0.5        -> AuditVerdict.BETTER
            else                                                                                     -> AuditVerdict.SAME
        }
        return ChangeAudit(entry, before, after, daysAfter, verdict)
    }

    fun window(steps: List<LearnerStep>): AuditWindow? {
        val bgs = steps.mapNotNull { it.bgMgdl }
        if (bgs.size < MIN_READINGS) return null
        val n = bgs.size.toDouble()
        return AuditWindow(
            inRangePct = bgs.count { it >= LOW && it <= HIGH } * 100.0 / n,
            lowPct = bgs.count { it < LOW } * 100.0 / n,
            highPct = bgs.count { it > HIGH } * 100.0 / n,
            readings = bgs.size
        )
    }
}

// ---------------------------------------------------------------------------------------------------------------------

/**
 * How well the loop predicted glucose 30 minutes ahead: [n] runs compared, mean error without sign ([maeMgdl]) and
 * the mean of prediction minus reality ([biasMgdl]: above 0 = the loop thought glucose would be higher than it was).
 */
data class PredictionCheck(val n: Int, val maeMgdl: Double, val biasMgdl: Double)

/**
 * Prediction error (user 12.12, "self-check"). A loop that keeps predicting higher than reality gives too much insulin
 * (and lower: too little). Report only.
 */
object PredictionErrorEngine {

    const val DAYS = 7
    const val MIN_RUNS = 50
    /** A bias this large (0.5 mmol/L) is shown as a hint. */
    const val BIAS_HINT_MGDL = 9.0
    private const val AHEAD_MS = 30 * 60_000L
    private const val MATCH_MS = 150_000L

    fun check(runs: List<ApsRun>, steps: List<LearnerStep>): PredictionCheck? {
        if (steps.isEmpty()) return null
        val first = steps.first().time
        val errors = runs.mapNotNull { run ->
            val predicted = run.predicted30Mgdl ?: return@mapNotNull null
            val at = run.time + AHEAD_MS
            val k = ((at - first + 150_000L) / 300_000L).toInt()
            val step = steps.getOrNull(k)?.takeIf { abs(it.time - at) <= MATCH_MS } ?: return@mapNotNull null
            val actual = step.bgMgdl ?: return@mapNotNull null
            predicted - actual
        }
        if (errors.size < MIN_RUNS) return null
        return PredictionCheck(errors.size, errors.map { abs(it) }.average(), errors.average())
    }

    /** Median of the predicted values at [time] + 30 min, from all prediction curves of one run. */
    fun predicted30(time: Long, points: List<Pair<Long, Double>>): Double? {
        val at = time + AHEAD_MS
        val v = points.filter { abs(it.first - at) <= MATCH_MS && it.second.isFinite() && it.second > 0.0 }.map { it.second }.sorted()
        if (v.isEmpty()) return null
        return if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2.0
    }
}

// ---------------------------------------------------------------------------------------------------------------------

/**
 * What the loop asked for against what the pump history shows ([days] days): SMB asked and not found, SMB found
 * without a loop request (from a loop run), temp basals asked and not running.
 */
data class DeliveryCheck(
    val days: Int,
    val smbAsked: Int,
    val smbMissed: Int,
    val smbExtra: Int,
    val tbrAsked: Int,
    val tbrMissed: Int,
) {

    /** Something to look at: more than 10 % of SMB or 20 % of temp basals not found, or an SMB nobody asked for. */
    val problem: Boolean
        get() = smbAsked > 0 && smbMissed * 10 > smbAsked || smbExtra > 0 || tbrAsked > 0 && tbrMissed * 5 > tbrAsked
}

/**
 * The independent observer (user 12.12): it checks what the loop asked for against what the pump history really holds.
 * Report only. An open loop, a stopped loop or a suspended pump also shows as "not found": the text says so.
 */
object DeliveryCheckEngine {

    const val DAYS = 3
    const val MIN_SMB_U = 0.05
    private const val AFTER_MS = 10 * 60_000L
    private const val BEFORE_MS = 60_000L

    fun check(runs: List<ApsRun>, boluses: List<BolusRecord>, tbrs: List<TbrRecord>, days: Int = DAYS): DeliveryCheck {
        val smbs = boluses.filter { it.smb }
        val asked = runs.filter { it.smbU >= MIN_SMB_U }
        val smbMissed = asked.count { run -> smbs.none { it.time >= run.time - BEFORE_MS && it.time <= run.time + AFTER_MS } }
        val smbExtra = smbs.count { b -> asked.none { b.time >= it.time - BEFORE_MS && b.time <= it.time + AFTER_MS } }
        val tbrAsked = runs.filter { it.tempRequested && it.durationMin > 0 }
        val tbrMissed = tbrAsked.count { run -> !tbrRunning(run, tbrs) }
        return DeliveryCheck(days, asked.size, smbMissed, smbExtra, tbrAsked.size, tbrMissed)
    }

    /** A temp basal of about the asked rate started in the 10 min after the run, or was already running then. */
    private fun tbrRunning(run: ApsRun, tbrs: List<TbrRecord>): Boolean {
        val probe = run.time + AFTER_MS / 2
        return tbrs.any { tb ->
            val started = tb.time >= run.time - BEFORE_MS && tb.time <= run.time + AFTER_MS
            val running = tb.time <= probe && probe < tb.time + tb.durationMs
            (started || running) && (!tb.absolute || abs(tb.rate - run.rate) <= 0.05 + 0.05 * run.rate)
        }
    }
}
