package app.aaps.plugins.aps.openAPSAIMI

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timeline
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.smoothing.Smoothing
import app.aaps.core.interfaces.smoothing.SmoothingContext
import app.aaps.plugins.smoothing.keys.UkfDoubleNonKey
import app.aaps.plugins.smoothing.keys.UkfIntNonKey
import app.aaps.plugins.smoothing.keys.UkfLongNonKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import app.aaps.plugins.smoothing.R as UkfR
import android.os.Environment
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorageHelper
import io.mockk.mockkStatic
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.LongPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.UnitDoublePreferenceKey
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalDecisionEngine
import app.aaps.plugins.aps.openAPSAutoISF.DetermineBasalAutoISF
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalPlanner
import app.aaps.plugins.aps.openAPSAIMI.basal.DynamicBasalController
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalNeuralLearner
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.validation.PumpCapabilityValidator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleFacade
import app.aaps.plugins.aps.openAPSAIMI.safety.HypoExposureMonitor
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Random
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.plugins.smoothing.UnscentedKalmanFilterPlugin
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Replays recorded loop cycles through the AIMI decision engine and writes what AIMI would have
 * decided at each one. It needs a prepared input file (`AIMI_REPLAY_IN`, gzipped JSON) and an output
 * path (`AIMI_REPLAY_OUT`); without them it is skipped, so the normal test runs never see it.
 *
 * The input may hold a person's health data: this test prints nothing of it, and the CI job that runs
 * it keeps both files encrypted.
 *
 * Limits of the replay, on purpose: AIMI's own sensitivity chain (PK/PD fusion, physio) is replaced by
 * the profile ISF, its learners are off, and every tick sees the same history AAPS really had.
 */
class HistoryReplayTest {

    private val minute = 60_000L

    // Isolate bytecode from synthetic(), which is near the JVM method-size limit.
    private class ParabolaReplayAudit(tokens: Set<String>, wAttr: Boolean) {
        private val modes = tokens.intersect(setOf("PBFIT_OFF7", "PBFIT_ON7", "PBFIT_ON5"))
        private val mode = modes.singleOrNull()
        private val enabled = tokens.contains("PBFIT_AUDIT")
        init {
            require(modes.size <= 1) { "one PBFIT mode only" }
            require(mode == null || (enabled && !wAttr)) { "PBFIT requires audit and no WATTR" }
        }
        val minimum = when (mode) {
            "PBFIT_ON5" -> 5
            "PBFIT_ON7", "PBFIT_OFF7" -> 7
            else -> 10
        }
        private val filter = if (mode in setOf("PBFIT_ON5", "PBFIT_ON7"))
            LabMinuteUkfCandidate(mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), mockk(relaxed = true)) else null
        private var windows = 0
        private var changed = 0

        fun values(winV: List<GV>): List<Double>? {
            val active = filter ?: return null
            val input = winV.asReversed().map { InMemoryGlucoseValue(timestamp = it.timestamp, value = it.value) }.toMutableList()
            runBlocking { active.smooth(input) }
            val output = input.asReversed().map { it.recalculated }
            check(output.size == winV.size && output.all { it.isFinite() })
            windows++
            if (output.indices.any { kotlin.math.abs(output[it] - winV[it].value) > 1e-8 }) changed++
            return output
        }

        fun report(out: JSONArray, t0: Long, days: Int, failed: Int) {
            if (!enabled) return
            fun day(row: JSONObject) = ((row.getLong("t") - t0) / 86_400_000L).toInt()
            val rows = (0 until out.length()).map { out.getJSONObject(it) }.filter { day(it) >= days / 2 }
            val valid = rows.filter { it.optDouble("bgTrue", Double.NaN).isFinite() }
            val daysObserved = rows.map { day(it) }.distinct().size
            require(daysObserved > 0 && valid.isNotEmpty())
            fun pct(test: (Double) -> Boolean) = 100.0 * valid.count { test(it.getDouble("bgTrue")) } / valid.size
            val factors = rows.map { it.optDouble("autoIsfFactor", Double.NaN) }.filter { it.isFinite() }
            val smb = rows.sumOf { it.optDouble("units", 0.0) }
            val basal = rows.indices.sumOf { i -> rows[minOf(i + 1, rows.lastIndex)].optDouble("deliv", 0.0) * 5.0 / 60.0 }
            val lowEpisodes = valid.indices.count { i -> valid[i].getDouble("bgTrue") < 70.0 &&
                (i == 0 || valid[i - 1].getDouble("bgTrue") >= 70.0) }
            val label = mode ?: "REF10"
            println("AIMI audit PBFIT mode=$label windows=$windows changed=$changed failed=$failed " +
                "trueTIR=${pct { it in 70.0..180.0 }} trueTBR=${pct { it < 70.0 }} trueTBR3=${pct { it < 54.0 }} " +
                "trueLowEpisodes=$lowEpisodes factorMean=${factors.average()} smbDay=${smb / daysObserved} " +
                "basalDay=${basal / daysObserved} days=$daysObserved")
            check(filter == null || windows > 0 && changed > 0) { "PBFIT smoothing not observed" }
        }
    }


    /**
     * Signal-only comparison. Candidate is a test-source copy of the UKF with a
     * single spacing-gate change; no app or replay dosing path uses it.
     * Each fit uses the whole smoothed prefix available at that tick, not future data.
     */
    @Test
    fun parabolaMinuteCandidateSignalOnly() {
        data class Fit(val r2: Double, val span: Int, val next: Double, val acceleration: Double)
        fun fit(values: List<Double>, minSpan: Int): Fit? {
            var best: Fit? = null
            for (span in (minSpan + 1)..minOf(47, values.lastIndex)) {
                if (span < 3) continue
                val m = Array(3) { DoubleArray(4) }
                for (j in 0..span) {
                    val x = -j / 5.0
                    val y = values[j]
                    val v = doubleArrayOf(1.0, x, x * x)
                    for (a in 0..2) {
                        for (b in 0..2) m[a][b] += v[a] * v[b]
                        m[a][3] += v[a] * y
                    }
                }
                var singular = false
                for (a in 0..2) {
                    val pivot = (a..2).maxByOrNull { kotlin.math.abs(m[it][a]) }!!
                    val tmp = m[a]; m[a] = m[pivot]; m[pivot] = tmp
                    val d = m[a][a]
                    if (kotlin.math.abs(d) < 1e-12) { singular = true; break }
                    for (b in a..3) m[a][b] /= d
                    for (c in 0..2) if (c != a) {
                        val f = m[c][a]
                        for (b in a..3) m[c][b] -= f * m[a][b]
                    }
                }
                if (singular) continue
                val c = m[0][3]; val b = m[1][3]; val a = m[2][3]
                val mean = values.take(span + 1).average()
                var ss = 0.0; var err = 0.0
                for (j in 0..span) {
                    val x = -j / 5.0; val y = values[j]
                    ss += (y - mean) * (y - mean)
                    val residual = y - (c + b * x + a * x * x)
                    err += residual * residual
                }
                val r2 = if (ss > 1e-12) 1.0 - err / ss else 0.0
                if (best == null || r2 >= best.r2) best = Fit(r2, span, a + b, 2.0 * a)
            }
            return best
        }
        data class Score(
            var n: Int = 0, var qualified: Int = 0, var err: Double = 0.0,
            var qualifiedErr: Double = 0.0, var falseFlat: Int = 0,
            var flips: Int = 0, var previous: Int = 0
        )
        val epoch = 1_700_000_000_000L
        val fixture = (0..47).map { j ->
            val x = -j / 5.0
            7.0 + 0.2 * x + 0.01 * x * x
        }
        val analytic = fit(fixture, 7)!!
        assertEquals(0.21, analytic.next, 1e-8)
        assertEquals(0.02, analytic.acceleration, 1e-8)
        var changedTotal = 0; var sampledTotal = 0
        for (scenario in listOf("flat", "turn", "oscillation")) {
            for (seed in 1..3) {
                val random = Random(seed.toLong())
                fun truth(i: Int): Double = when (scenario) {
                    "flat" -> 7.0
                    "turn" -> 7.0 + if (i <= 85) i * 0.025 else 85 * 0.025 - (i - 85) * 0.045
                    else -> 7.0 + 1.2 * kotlin.math.sin(i / 18.0)
                }
                val raw = (0 until 180).map { i -> truth(i) + (random.nextDouble() - 0.5) * 0.8 }
                val filter = LabMinuteUkfCandidate(mockk(relaxed = true), mockk(relaxed = true),
                    mockk(relaxed = true), mockk(relaxed = true))
                val scores = Array(3) { Score() }
                var changed = 0
                for (end in raw.indices) {
                    val data = (end downTo maxOf(0, end - 60)).map { i ->
                        InMemoryGlucoseValue(timestamp = epoch + i * minute, value = raw[i] * 18.0)
                    }.toMutableList()
                    runBlocking { filter.smooth(data) }
                    val smoothed = data.map { it.recalculated / 18.0 }
                    assertEquals(true, smoothed.all { it.isFinite() })
                    if (kotlin.math.abs(smoothed.first() - raw[end]) > 1e-8) changed++
                    if (end < 47 || end + 5 >= raw.size || end % 5 != 0) continue
                    val rv = data.map { it.value / 18.0 }
                    val actual = truth(end + 5) - truth(end)
                    for ((k, pair) in listOf(rv to 7, smoothed to 7, smoothed to 5).withIndex()) {
                        val result = fit(pair.first, pair.second)!!
                        val score = scores[k]
                        val error = kotlin.math.abs(result.next - actual)
                        score.n++; score.err += error
                        if (result.r2 >= 0.9) {
                            score.qualified++; score.qualifiedErr += error
                            // Engineering-only false slope flag on known constant synthetic input.
                            if (scenario == "flat" && kotlin.math.abs(result.next) >= 0.1) score.falseFlat++
                            val sign = if (result.acceleration > 1e-8) 1 else if (result.acceleration < -1e-8) -1 else 0
                            if (score.previous != 0 && sign != 0 && sign != score.previous) score.flips++
                            if (sign != 0) score.previous = sign
                        }
                    }
                }
                changedTotal += changed; sampledTotal += raw.size
                assertEquals(true, changed > 0, "minute candidate must not silently return raw")
                println("AIMI audit PARABOLA_MINUTE scenario=$scenario seed=$seed changed=$changed/${raw.size}")
                for ((k, name) in listOf("OFF7", "ON7", "ON5").withIndex()) {
                    val v = scores[k]
                    assertEquals(true, v.n > 0)
                    println("AIMI audit PARABOLA_METRIC scenario=$scenario seed=$seed variant=$name n=${v.n} qualified=${v.qualified} mae5=${v.err / v.n} qualifiedMae5=${if (v.qualified > 0) v.qualifiedErr / v.qualified else Double.NaN} falseFlat=${v.falseFlat} flips=${v.flips}")
                }
            }
        }
        println("AIMI audit PARABOLA_CANDIDATE changed=$changedTotal/$sampledTotal status=TEST_ONLY_SIGNAL_NOT_APK")
    }


    /**
     * Synthetic signal-only integration check for the actual UKF plugin.
     * Each output sample sees only the prefix available at that time.
     * Never label an identity/fallback channel a successful ON experiment.
     * No loop, insulin calculation, preference write outside mocks or pump connection.
     */
    @Test
    fun parabolaSignalAuditRealUkfMinuteInputAndFiveMinuteControl() {
        val epoch = 1_700_000_000_000L
        fun syntheticValue(i: Int): Double =
            125.0 + 14.0 * kotlin.math.sin(i / 16.0) + if (i % 2 == 0) 4.0 else -4.0
        fun plugin() = UnscentedKalmanFilterPlugin(
            mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true)
        )
        fun trace(step: Int): List<Pair<Double, Double>> {
            val ukf = plugin()
            return (0 until 120 step step).map { end ->
                val data = (end downTo maxOf(0, end - 60) step step).map { i ->
                    InMemoryGlucoseValue(timestamp = epoch + i * minute, value = syntheticValue(i))
                }.toMutableList()
                runBlocking { ukf.smooth(data) }
                val raw = syntheticValue(end)
                val output = data.first().recalculated
                assertEquals(true, output.isFinite())
                raw to output
            }
        }
        val minuteTrace = trace(1)
        val fiveMinuteTrace = trace(5)
        fun changed(trace: List<Pair<Double, Double>>) =
            trace.count { kotlin.math.abs(it.first - it.second) > 1e-8 }
        val minuteChanged = changed(minuteTrace)
        val fiveMinuteChanged = changed(fiveMinuteTrace)
        assertEquals(120, minuteTrace.size)
        assertEquals(24, fiveMinuteTrace.size)
        assertEquals(true, fiveMinuteChanged > 0, "UKF five-minute positive control must actually smooth")
        val status = if (minuteChanged == 0) "FALLBACK_NOT_TESTED" else "INSTRUMENTED_INPUT_ONLY"
        // This is an evidence gate, not a clinical or closed-loop pass.
        println("AIMI audit PARABOLA_UKF minuteChanged=$minuteChanged/120 fiveMinuteChanged=$fiveMinuteChanged/24 status=$status")
        // Compact synthetic fixture for lab/aimi-replay/parabola_signal_audit.js; no personal values.
        val samples = JSONArray()
        minuteTrace.forEachIndexed { index, pair ->
            samples.put(JSONObject().put("minute", index)
                .put("raw", pair.first / 18.0).put("smoothed", pair.second / 18.0))
        }
        println("AIMI audit PARABOLA_FIXTURE " + JSONObject()
            .put("provenance", "instrumented-synthetic-ukf").put("samples", samples).toString())
    }


    // Dimensionless clock-hour shape ratios only; no absolute glucose values or patient metadata.
    private val anonymizedMeanShape = doubleArrayOf(
        1.048, 0.902, 0.873, 0.880, 0.937, 0.984, 0.978, 0.977,
        1.066, 0.995, 1.030, 0.931, 1.037, 1.075, 1.147, 1.104,
        1.029, 1.084, 0.925, 1.047, 1.157, 0.955, 0.888, 0.950
    )
    private val anonymizedSdShape = doubleArrayOf(
        0.828, 0.756, 0.489, 0.570, 0.464, 0.434, 0.469, 0.751,
        1.175, 1.156, 0.937, 0.843, 0.967, 0.873, 1.411, 1.414,
        1.262, 1.277, 1.433, 1.530, 1.493, 1.525, 1.017, 0.925
    )

    private data class HourlyShape(val meanRatio: DoubleArray, val sdRatio: DoubleArray)

    private fun normalizedHourlyShape(samples: List<Pair<Int, Double>>): HourlyShape {
        require(samples.isNotEmpty()) { "SHAPEAUDIT has no sensor samples" }
        val buckets = Array(24) { ArrayList<Double>() }
        samples.forEach { (hour, value) ->
            require(hour in 0..23 && value.isFinite()) { "SHAPEAUDIT sample is invalid" }
            buckets[hour].add(value)
        }
        require(buckets.all { it.size >= 2 }) { "SHAPEAUDIT needs samples in all 24 clock hours" }
        val means = DoubleArray(24) { buckets[it].average() }
        val sds = DoubleArray(24) { hour ->
            val mean = means[hour]
            Math.sqrt(buckets[hour].sumOf { (it - mean) * (it - mean) } / buckets[hour].size)
        }
        val meanBase = means.average()
        val sdBase = sds.average()
        require(meanBase.isFinite() && meanBase > 0.0 && sdBase.isFinite() && sdBase > 0.0) {
            "SHAPEAUDIT normalization base is invalid"
        }
        return HourlyShape(
            DoubleArray(24) { means[it] / meanBase },
            DoubleArray(24) { sds[it] / sdBase }
        )
    }

    @Test
    fun shapeAuditRatiosPreserveClockHourOrderAndNormalizeBothCurves() {
        val samples = (0 until 24).flatMap { hour ->
            listOf(hour to (100.0 + hour), hour to (102.0 + hour))
        }
        val shape = normalizedHourlyShape(samples)
        assertEquals(1.0, shape.meanRatio.average(), 1e-9)
        assertEquals(1.0, shape.sdRatio.average(), 1e-9)
        assertEquals(true, shape.meanRatio[23] > shape.meanRatio[0])
        assertThrows(IllegalArgumentException::class.java) {
            normalizedHourlyShape(samples.filterNot { it.first == 23 })
        }
    }

    // RGSHADOW: retrospective event evidence only. No prediction, proposed dose or pump command.
    private data class ReboundAuditEvent(val treatmentIndex: Int, val crossingIndex: Int)

    private fun reboundAuditEvents(rows: List<JSONObject>): List<ReboundAuditEvent> {
        val events = ArrayList<ReboundAuditEvent>()
        var treatment = -1
        var recovered = false
        var previousTime: Long? = null
        var previousBg = Double.NaN
        for ((i, row) in rows.withIndex()) {
            val t = row.optLong("t", Long.MIN_VALUE)
            val bg = row.optDouble("bg", Double.NaN)
            val prev = previousTime
            if (t == Long.MIN_VALUE || !bg.isFinite() || row.has("error") ||
                row.optBoolean("sensorGap")) {
                treatment = -1
                recovered = false
                previousTime = null
                previousBg = Double.NaN
                continue
            }
            if (prev != null && t - prev != 5 * minute) {
                treatment = -1
                recovered = false
                previousBg = Double.NaN
            }
            if (treatment >= 0 && t - rows[treatment].getLong("t") > 180 * minute) {
                treatment = -1
                recovered = false
            }
            // Detect a new measured low before recording any treatment at this same tick.
            if (treatment >= 0 && recovered && previousBg >= 70.0 && bg < 70.0) {
                events.add(ReboundAuditEvent(treatment, i))
                recovered = false
            }
            if (row.optDouble("hypo", 0.0) > 0.0) {
                treatment = i
                recovered = bg >= 70.0
            } else if (treatment >= 0 && bg >= 70.0) {
                recovered = true
            }
            previousTime = t
            previousBg = bg
        }
        return events
    }

    @Test
    fun reboundAuditFindsRepeatLowOnlyAfterObservedRecovery() {
        fun sample(min: Int, bg: Double?, hypo: Double = 0.0): JSONObject =
            JSONObject().put("t", min * minute).put("bg", bg ?: JSONObject.NULL).put("hypo", hypo)
        val rows = listOf(
            sample(0, 65.0, 5.0), sample(5, 64.0), sample(10, 78.0),
            sample(15, 65.0, 5.0), sample(20, 75.0), sample(25, 68.0),
            sample(30, null), sample(35, 80.0), sample(40, 65.0)
        )
        val before = rows.map { it.toString() }
        assertEquals(listOf(ReboundAuditEvent(0, 3), ReboundAuditEvent(3, 5)), reboundAuditEvents(rows))
        assertEquals(before, rows.map { it.toString() })
        assertEquals(emptyList<ReboundAuditEvent>(), reboundAuditEvents(listOf(
            sample(0, 65.0, 5.0), sample(5, 80.0), sample(15, 65.0)
        )))
        assertEquals(emptyList<ReboundAuditEvent>(), reboundAuditEvents(listOf(
            sample(0, 65.0, 5.0), sample(5, 64.0), sample(10, 63.0)
        )))
    }

    private fun protectionExclusionReason(row: JSONObject, t0: Long): String? = when {
        !row.has("bg") -> "missing-bg"
        row.optLong("t", Long.MIN_VALUE) < t0 + 24 * 60 * minute -> "sensor-start"
        row.optBoolean("falseLow") -> "false-low"
        row.optBoolean("sensorGap") -> "sensor-gap"
        // LAPROTECT is deliberately all-cause: post-treatment/rebound lows still count as safety evidence.
        else -> null
    }

    private fun isProtectionRow(row: JSONObject, t0: Long): Boolean =
        protectionExclusionReason(row, t0) == null

    // Basal evidence is judged over the hour whose glucose change is being explained.
    // Meal exclusion is handled separately by the 5 h meal window / explicit LBTAIL rule;
    // scanning the preceding 5 h for afterMeal made LBTAIL impossible and rejected nearly every hour.
    private fun isBasalEvidenceRow(row: JSONObject): Boolean =
        // Delivered insulin is represented in the activity convolution used by hourNeeds().
        // Excluding every row within 3 h of any bolus made usable basal windows vanish under SMB.
        !(row.optBoolean("afterHypo") ||
            row.optBoolean("oldCannula") || row.optBoolean("sensorGap") ||
            row.optBoolean("activity") || row.optBoolean("illness") || row.optBoolean("falseLow"))

    // A low may teach the percentage card only when its cause is attributable to fasting or a meal bolus.
    // Other clean readings remain in the denominator; contaminated rows are excluded from both numerator and denominator.
    private fun isPercentageLearningRow(row: JSONObject): Boolean {
        if (!row.has("bg") || row.optBoolean("falseLow") || row.optBoolean("sensorGap") ||
            row.optBoolean("oldCannula") || row.optBoolean("activity") || row.optBoolean("illness")) return false
        if (row.getDouble("bg") < 70.0)
            return row.optString("hypoCause") == "fasting" || row.optString("hypoCause") == "meal_bolus"
        // Do not let rebound or correction-only time dilute the low-rate denominator.
        return !row.optBoolean("afterHypo") && !row.optBoolean("afterSmb") &&
            (!row.optBoolean("afterManual") || row.optBoolean("afterMeal"))
    }

    private fun classifyHypoCause(
        smbWithin2h: Boolean,
        mealBolusWithin3h: Boolean,
        reboundWithin3h: Boolean,
        afterMeal: Boolean,
        afterManual: Boolean,
        afterSmb: Boolean,
        afterHypo: Boolean,
    ): String {
        val causes = listOfNotNull(
            if (smbWithin2h) "smb" else null,
            if (mealBolusWithin3h) "meal_bolus" else null,
            if (reboundWithin3h) "rebound" else null,
        )
        return when {
            causes.size > 1 -> "ambiguous"
            causes.size == 1 -> causes.first()
            !afterMeal && !afterManual && !afterSmb && !afterHypo -> "fasting"
            else -> "other"
        }
    }

    private fun explainLowCause(row: JSONObject, minRateMeal: Boolean): String = when {
        row.optBoolean("sensorGap") || row.optBoolean("falseLow") -> "sensor"
        row.optBoolean("oldCannula") -> "cannula"
        row.optBoolean("illness") -> "illness"
        row.optBoolean("activity") -> "activity"
        row.optBoolean("afterHypo") || row.optString("hypoCause") == "rebound" -> "rebound"
        minRateMeal -> "COB-min-rate"
        row.optString("hypoCause") == "ambiguous" -> "ambiguous"
        row.optString("hypoCause") == "meal_bolus" -> "meal-bolus"
        row.optString("hypoCause") == "smb" -> "SMB"
        row.optString("hypoCause") == "fasting" -> "fasting"
        row.optBoolean("afterManual") -> "manual-correction"
        else -> "other"
    }

    private fun explainLowEvidence(row: JSONObject, minRateMeal: Boolean): String {
        val flags = ArrayList<String>()
        if (row.optBoolean("afterHypo")) flags.add("after-hypo")
        if (row.optBoolean("afterSmb")) flags.add("after-SMB")
        if (row.optBoolean("afterManual")) flags.add("after-manual")
        if (row.optBoolean("afterMeal")) flags.add("after-meal")
        if (row.optBoolean("oldCannula")) flags.add("cannula>72h")
        if (row.optBoolean("sensorGap")) flags.add("sensor-gap")
        if (row.optBoolean("falseLow")) flags.add("false-low")
        if (row.optBoolean("illness")) flags.add("illness")
        if (row.optBoolean("activity")) flags.add("activity")
        if (minRateMeal) flags.add("COB-min-rate-meal")
        flags.add("base=${row.optString("hypoCause", "unavailable")}")
        return flags.joinToString("+").ifBlank { "none" }
    }

    private fun protectionBlocksInsulinIncrease(validDays: Int, lowPct: Double): Boolean =
        validDays < 3 || lowPct > 3.0

    // Test oracle for the LAPROTECT pct- source switch.
    private fun percentageDecreaseGate(laProtect: Boolean, protectionLowPct: Double, percentageLearningLowPct: Double): Boolean =
        (if (laProtect) protectionLowPct else percentageLearningLowPct) > 4.0

    private fun percentageRestoreReady(
        pctBack: Boolean, blocked: Boolean, pctNow: Double, eligibleLowPct: Double, consecutiveChecks: Int,
    ): Boolean = pctBack && !blocked && pctNow < 0.9999 && eligibleLowPct <= 2.0 && consecutiveChecks >= 2

    private fun isfHasLowInCausalWindow(bg: DoubleArray, k: Int): Boolean {
        require(k >= 36 && k + 36 <= bg.size) { "ISF causal window is outside the BG series" }
        return (k - 36 until k).any { bg[it] < 70.0 } || (k until k + 36).any { bg[it] < 70.0 }
    }

    private fun hasRecentHypoEvidence(bg: Double, hypoCarbs: Double): Boolean =
        hypoCarbs > 0.0 || (bg.isFinite() && bg < 70.0)

    private data class SyntheticStressTokens(
        val outlierDay: Int? = null,
        val outlierMultiplier: Double = 1.0,
        val gapMinutes: Int? = null,
    )

    private fun parseSyntheticStressTokens(prefsText: String, days: Int): SyntheticStressTokens {
        val tokens = prefsText.trim().split(Regex("[,\\s]+")).filter { it.isNotBlank() }
        val outlierTokens = tokens.filter { it.startsWith("OUTDAY") }
        require(outlierTokens.size <= 1) { "use at most one OUTDAY_<day>_<factor> token" }
        val outlier = outlierTokens.singleOrNull()?.let { token ->
            val match = Regex("^OUTDAY_([0-9]+)_([0-9]+(?:\\.[0-9]+)?)$").matchEntire(token)
                ?: throw IllegalArgumentException("invalid OUTDAY token: $token")
            val day = match.groupValues[1].toInt()
            val factor = match.groupValues[2].toDouble()
            require(day in 1..days) { "OUTDAY day must be in 1..$days" }
            require(factor.isFinite() && factor > 0.0) { "OUTDAY factor must be finite and > 0" }
            day to factor
        }
        val gapTokens = tokens.filter { it.startsWith("GAP") }
        require(gapTokens.size <= 1) { "use exactly one GAP_15, GAP_30 or GAP_60 token" }
        val gapMinutes = gapTokens.singleOrNull()?.let { token ->
            val match = Regex("^GAP_(15|30|60)$").matchEntire(token)
                ?: throw IllegalArgumentException("invalid GAP token: $token")
            match.groupValues[1].toInt()
        }
        if (gapMinutes != null) {
            require(days >= 4) { "GAP requires at least four synthetic days" }
            require(tokens.contains("LACAUSE")) { "GAP requires LACAUSE so causal audit can reject blackout and recovery windows" }
        }
        return SyntheticStressTokens(outlier?.first, outlier?.second ?: 1.0, gapMinutes)
    }

    private fun assertAuditReconciles(card: String, candidates: Int, accepted: Int, rejected: Int) {
        check(candidates >= 0 && accepted >= 0 && rejected >= 0) { "negative $card audit counter" }
        check(candidates == accepted + rejected) {
            "$card audit mismatch: candidates=$candidates accepted=$accepted rejected=$rejected"
        }
    }

    @Test
    fun `synthetic stress tokens validate their boundaries`() {
        val parsed = parseSyntheticStressTokens("SYNTH_7 LACAUSE OUTDAY_4_1.3 GAP_15", 7)
        val commaParsed = parseSyntheticStressTokens("SYNTH_7,LACAUSE,OUTDAY_4_1.3,GAP_15", 7)
        assertEquals(4, commaParsed.outlierDay)
        assertEquals(15, commaParsed.gapMinutes)
        assertEquals(4, parsed.outlierDay)
        assertEquals(1.3, parsed.outlierMultiplier, 0.000001)
        assertEquals(15, parsed.gapMinutes)
        assertEquals(30, parseSyntheticStressTokens("SYNTH_7 LACAUSE GAP_30", 7).gapMinutes)
        assertEquals(60, parseSyntheticStressTokens("SYNTH_7 LACAUSE GAP_60", 7).gapMinutes)
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 GAP_15", 7) }
        assertEquals(0.7, parseSyntheticStressTokens("SYNTH_7 OUTDAY_7_0.7", 7).outlierMultiplier, 0.000001)
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_3 GAP_15", 3) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 OUTDAY_0_1.3", 7) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 OUTDAY_8_1.3", 7) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 OUTDAY_4_0", 7) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 OUTDAY_4_1.3 OUTDAY_5_0.7", 7) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 LACAUSE GAP_20", 7) }
        assertThrows(IllegalArgumentException::class.java) { parseSyntheticStressTokens("SYNTH_7 GAP_15 GAP_30", 7) }
    }

    @Test
    fun `LAPROTECT includes all causes but excludes invalid low rows`() {
        val start = 1_000_000L
        val smbLow = JSONObject().put("t", start + 24 * 60 * minute).put("bg", 65.0)
            .put("hypoCause", "smb").put("oldCannula", true).put("activity", true).put("illness", true)
        assertEquals(true, isProtectionRow(smbLow, start))
        assertEquals(false, isProtectionRow(JSONObject().put("t", start + 23 * 60 * minute).put("bg", 65.0), start))
        assertEquals(false, isProtectionRow(JSONObject().put("t", start + 24 * 60 * minute).put("falseLow", true).put("bg", 65.0), start))
        assertEquals(false, isProtectionRow(JSONObject().put("t", start + 24 * 60 * minute).put("sensorGap", true).put("bg", 65.0), start))
        val reboundLow = JSONObject().put("t", start + 24 * 60 * minute).put("afterHypo", true).put("bg", 65.0)
        assertEquals(true, isProtectionRow(reboundLow, start))
        assertEquals(null, protectionExclusionReason(reboundLow, start))

        assertEquals(false, percentageRestoreReady(true, false, 0.9, 1.0, 1))
        assertEquals(true, percentageRestoreReady(true, false, 0.9, 1.0, 2))
        assertEquals(false, percentageRestoreReady(true, true, 0.9, 1.0, 2))
        assertEquals(false, percentageRestoreReady(true, false, 0.9, 2.1, 2))
        assertEquals(false, percentageRestoreReady(true, false, 1.0, 0.0, 2))

        val isfBg = DoubleArray(100) { 120.0 }
        isfBg[14] = 65.0; assertEquals(true, isfHasLowInCausalWindow(isfBg, 50))
        isfBg[14] = 120.0; isfBg[50] = 65.0; assertEquals(true, isfHasLowInCausalWindow(isfBg, 50))
        isfBg[50] = 120.0; isfBg[86] = 65.0; assertEquals(false, isfHasLowInCausalWindow(isfBg, 50))
        assertThrows(IllegalArgumentException::class.java) { isfHasLowInCausalWindow(isfBg, 20) }
        assertEquals(true, hasRecentHypoEvidence(65.0, 0.0))
        assertEquals(true, hasRecentHypoEvidence(110.0, 15.0))
        assertEquals(false, hasRecentHypoEvidence(110.0, 0.0))
        assertEquals(false, hasRecentHypoEvidence(Double.NaN, 0.0))

        assertEquals(true, isPercentageLearningRow(JSONObject().put("bg", 65.0).put("hypoCause", "fasting")))
        assertEquals(true, isPercentageLearningRow(JSONObject().put("bg", 65.0).put("hypoCause", "meal_bolus")))
        assertEquals(true, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("afterMeal", true)))
        assertEquals(false, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("afterHypo", true)))
        assertEquals(true, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("afterInsulin", true)))
        assertEquals(false, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("activity", true)))
        assertEquals(false, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("illness", true)))
        assertEquals(false, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("falseLow", true)))
        assertEquals(false, isBasalEvidenceRow(JSONObject().put("bg", 120.0).put("sensorGap", true)))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 65.0).put("hypoCause", "smb")))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 65.0).put("hypoCause", "ambiguous")))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 65.0).put("hypoCause", "fasting").put("activity", true)))
        assertEquals(true, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("activity", false)))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("afterHypo", true)))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("afterSmb", true)))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("afterManual", true)))
        assertEquals(true, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("afterManual", true).put("afterMeal", true)))
        assertEquals(false, isPercentageLearningRow(JSONObject().put("bg", 120.0).put("sensorGap", true)))
        assertEquals("fasting", classifyHypoCause(false, false, false, false, false, false, false))
        assertEquals("smb", classifyHypoCause(true, false, false, true, false, true, false))
        assertEquals("meal_bolus", classifyHypoCause(false, true, false, true, true, false, false))
        assertEquals("rebound", classifyHypoCause(false, false, true, false, false, false, true))
        assertEquals("ambiguous", classifyHypoCause(true, true, false, true, true, true, false))
        assertEquals("other", classifyHypoCause(false, false, false, true, false, false, false))
        assertEquals("sensor-start", protectionExclusionReason(JSONObject().put("t", start + 23 * 60 * minute).put("bg", 65.0), start))
        assertEquals("false-low", protectionExclusionReason(JSONObject().put("t", start + 24 * 60 * minute).put("falseLow", true).put("bg", 65.0), start))
        assertEquals("sensor-gap", protectionExclusionReason(JSONObject().put("t", start + 24 * 60 * minute).put("sensorGap", true).put("bg", 65.0), start))
        assertEquals("missing-bg", protectionExclusionReason(JSONObject().put("t", start + 24 * 60 * minute), start))
    }

    @Test
    fun `LEXPL explains low causes without hiding overlapping evidence`() {
        assertEquals("sensor", explainLowCause(JSONObject().put("hypoCause", "rebound").put("afterHypo", true).put("sensorGap", true), false))
        assertEquals("cannula", explainLowCause(JSONObject().put("oldCannula", true), false))
        assertEquals("illness", explainLowCause(JSONObject().put("illness", true), false))
        assertEquals("activity", explainLowCause(JSONObject().put("activity", true), false))
        assertEquals("rebound", explainLowCause(JSONObject().put("hypoCause", "rebound").put("afterHypo", true), false))
        assertEquals("COB-min-rate", explainLowCause(JSONObject().put("hypoCause", "meal_bolus"), true))
        assertEquals("ambiguous", explainLowCause(JSONObject().put("hypoCause", "ambiguous"), false))
        assertEquals("meal-bolus", explainLowCause(JSONObject().put("hypoCause", "meal_bolus"), false))
        assertEquals("SMB", explainLowCause(JSONObject().put("hypoCause", "smb"), false))
        assertEquals("fasting", explainLowCause(JSONObject().put("hypoCause", "fasting"), false))
        assertEquals("manual-correction", explainLowCause(JSONObject().put("afterManual", true), false))
        assertEquals("other", explainLowCause(JSONObject().put("hypoCause", "other"), false))
        val evidence = explainLowEvidence(JSONObject().put("hypoCause", "meal_bolus").put("afterHypo", true).put("afterMeal", true), true)
        assertEquals(true, evidence.contains("after-hypo"))
        assertEquals(true, evidence.contains("COB-min-rate-meal"))
        assertEquals(true, evidence.contains("base=meal_bolus"))
    }

    @Test
    fun `LAPROTECT pct decrease uses all cause protection lows while legacy uses learning lows`() {
        assertEquals(true, percentageDecreaseGate(true, 4.01, 0.0))
        assertEquals(false, percentageDecreaseGate(true, 4.0, 9.0))
        assertEquals(false, percentageDecreaseGate(false, 9.0, 4.0))
        assertEquals(true, percentageDecreaseGate(false, 0.0, 4.01))
    }

    @Test
    fun `LAPROTECT blocks insulin increases at the strict three percent boundary`() {
        assertEquals(true, protectionBlocksInsulinIncrease(2, 0.0))
        assertEquals(false, protectionBlocksInsulinIncrease(3, 3.0))
        assertEquals(true, protectionBlocksInsulinIncrease(3, 3.0001))
        assertEquals(true, protectionBlocksInsulinIncrease(7, 4.0))
    }

    @Test
    fun `learning audit reconciliation guard rejects missing candidates`() {
        assertAuditReconciles("CR", 5, 3, 2)
        assertThrows(IllegalStateException::class.java) { assertAuditReconciles("ISF", 5, 3, 1) }
    }

    // Give each simulated minute the same correction draw in both arms of a paired test.
    // Leaving manual correction draws in the sensor RNG makes a changed treatment shift later noise.
    private class WeightExamRandom(seed: Long, minutes: Int) {
        private val correctionDraws = Random(seed xor 0x5741495250414952L).let { rng ->
            DoubleArray(minutes) { rng.nextDouble() }
        }

        private var disturbances = 0L
        private var disturbanceHash = 0L

        fun correctionAt(minute: Int): Double = correctionDraws[minute]

        fun observeDisturbance(body: Double, sensor: Double, spike: Double) {
            disturbanceHash = ((disturbanceHash * 31 + body.toBits()) * 31 + sensor.toBits()) * 31 + spike.toBits()
            disturbances++
        }

        fun report(out: JSONArray, from: Long) {
            var samples = 0
            var lows = 0
            var severe = 0
            var highs = 0
            var lowEpisodes = 0
            var severeStreak = 0
            var longestSevere = 0
            var previousLow = false
            var treatment = 0.0
            for (i in 0 until out.length()) {
                val row = out.getJSONObject(i)
                if (row.getLong("t") < from) continue
                val bg = row.getDouble("bgTrue")
                check(bg.isFinite())
                samples++
                if (bg < 70.0) {
                    lows++
                    if (!previousLow) lowEpisodes++
                }
                previousLow = bg < 70.0
                if (bg < 54.0) {
                    severe++
                    severeStreak++
                    longestSevere = maxOf(longestSevere, severeStreak)
                } else severeStreak = 0
                if (bg > 180.0) highs++
                treatment += row.getDouble("hypo")
            }
            println("AIMI audit WPAIR minutes=$disturbances noiseHash=$disturbanceHash")
            println("AIMI audit WPAIR safety: samples=$samples low=$lows severe=$severe high=$highs " +
                "lowEpisodes=$lowEpisodes longestSevere=$longestSevere treatment=$treatment")
        }
    }

    private fun weightTraceNoise(times: LongArray, values: List<GV>, now: Long, threshold: Double): Boolean {
        if (values.size < 17 || now - times[times.size - 16] > 20 * minute) return true
        val roughness = (values.size - 15 until values.size).sumOf { i ->
            abs(values[i].value - 2 * values[i - 1].value + values[i - 2].value)
        } / 15.0
        return !roughness.isFinite() || roughness > threshold
    }

    private fun treatmentFollowsNewLow(
        now: Long, treatment: Long, priorTreatment: Long?, times: LongArray, values: List<GV>
    ): Boolean {
        if (now - treatment !in 0 until 5 * minute) return false
        if (priorTreatment != null && treatment - priorTreatment <= 180 * minute) return false
        val i = times.binarySearch(treatment)
        return i >= 2 && times[i] - times[i - 1] == minute && times[i - 1] - times[i - 2] == minute &&
            values[i].value < 70.0 && values[i - 1].value < 70.0 && values[i - 2].value >= 70.0
    }

    @Test
    fun `weight trace separates treatment after a new low from earlier treatment`() {
        val start = 10 * minute
        val times = LongArray(5) { start + it * minute }
        val values = listOf(77.0, 72.0, 69.0, 66.0, 65.0).mapIndexed { i, bg ->
            GV(timestamp = times[i], raw = null, value = bg, trendArrow = TrendArrow.NONE,
                noise = null, sourceSensor = SourceSensor.UNKNOWN)
        }
        check(treatmentFollowsNewLow(times.last(), times[3], null, times, values))
        check(!treatmentFollowsNewLow(times.last(), times[1], null, times, values))
        check(!treatmentFollowsNewLow(times.last(), times[3], start - 60 * minute, times, values))
        check(!treatmentFollowsNewLow(times.last(), times[3] - 30_000L, null, times, values))
        check(!treatmentFollowsNewLow(times.last() + 5 * minute, times[3], null, times, values))
    }

    @Test
    fun `paired weight exam keeps correction draws fixed at the same time`() {
        val first = WeightExamRandom(1, 200)
        val second = WeightExamRandom(1, 200)
        val differentSeed = WeightExamRandom(2, 200)
        assertEquals(first.correctionAt(5), second.correctionAt(5))
        // An opportunity unique to the first arm cannot advance its later draws.
        first.correctionAt(19)
        assertEquals(first.correctionAt(150), second.correctionAt(150))
        check(first.correctionAt(150) != differentSeed.correctionAt(150))
    }

    private enum class WeightProbe(val step: Double, val bounds: ClosedFloatingPointRange<Double>) {
        ACCE(0.01, 0.0..1.0), BRAKE(0.02, 0.0..1.0), PP(0.001, 0.0..0.15),
        DURA(0.10, 0.0..3.0), LOWER(0.02, 0.0..2.0), HIGHER(0.02, 0.0..2.0),
        MIN(0.05, 0.3..1.0), MAX(0.05, 1.0..3.0);

        fun value(weights: AisfWeights): Double = with(weights) {
            when (this@WeightProbe) {
                ACCE -> acce
                BRAKE -> brake
                PP -> pp
                DURA -> dura
                LOWER -> lower
                HIGHER -> higher
                MIN -> min
                MAX -> max
            }
        }

        fun set(weights: AisfWeights, value: Double): AisfWeights = with(weights) {
            when (this@WeightProbe) {
                ACCE -> copy(acce = value)
                BRAKE -> copy(brake = value)
                PP -> copy(pp = value)
                DURA -> copy(dura = value)
                LOWER -> copy(lower = value)
                HIGHER -> copy(higher = value)
                MIN -> copy(min = value)
                MAX -> copy(max = value)
            }
        }
    }

    private data class ProbeChange(val setting: WeightProbe, val up: Boolean)

    // Compare the two proposed channels separately. No assumed glucose effect or delivery acknowledgement.
    private data class ProbeDecision(val smb: Double, val nextBasal: Double) {
        fun effectFrom(base: ProbeDecision): Int {
            val smbDelta = smb - base.smb
            val basalDelta = nextBasal - base.nextBasal
            val up = smbDelta > 1e-8 || basalDelta > 1e-8
            val down = smbDelta < -1e-8 || basalDelta < -1e-8
            return when {
                up && down -> 2
                up -> 1
                down -> -1
                else -> 0
            }
        }

        fun requireSameAs(shadow: ProbeDecision) {
            val values = listOf(smb, nextBasal, shadow.smb, shadow.nextBasal)
            if (values.any { !it.isFinite() || it < 0.0 } || shadow.effectFrom(this) != 0) throw WeightModelMismatch()
        }
    }

    private class WeightModelMismatch : RuntimeException()

    private data class WeightFrame(
        val time: Long, val bg: Double?, val profile: List<Double>, val blocked: String?,
        val effects: Map<ProbeChange, Int> = emptyMap(), val treatmentAfterNewLow: Boolean = false
    )

    // Synthetic surveillance only. Inputs below are frozen before the following hour is observed.
    private data class DecisionContext(
        val iob: Double, val activity: Double, val cob: Double, val delta: Double, val shortDelta: Double,
        val longDelta: Double, val sensorAge: Long, val meal: Boolean, val manual: Boolean, val smb: Boolean,
        val correction: Boolean, val newMeal: Boolean, val treatment: Boolean, val exercise: Boolean,
        val illness: Boolean, val unreliable: Boolean, val profileIsf: Double
    ) {
        fun exclusion(): String? = when {
            unreliable || sensorAge != 0L -> "sensor"
            exercise -> "exercise"
            illness -> "illness"
            treatment -> "rescue"
            correction -> "correction"
            newMeal -> "meal-entry"
            listOf(iob, activity, cob, delta, shortDelta, longDelta, profileIsf).any { !it.isFinite() } ||
                cob < 0 || profileIsf <= 0 -> "invalid"
            cob > 0 && !meal -> "unknown-carbs"
            else -> null
        }

        fun situation(): String {
            val food = when {
                cob > 0 -> "absorbing"
                meal -> "postmeal"
                else -> "fasting"
            }
            val trend = when {
                delta * shortDelta < 0 || shortDelta * longDelta < 0 -> "turn"
                shortDelta > 0 -> "rise"
                shortDelta < 0 -> "fall"
                else -> "flat"
            }
            val insulin = when {
                iob > 0 && activity > 0 -> "active"
                iob <= 0 && activity <= 0 -> "nonpositive"
                else -> "mixed"
            }
            val history = when {
                manual && smb -> "both"
                manual -> "manual"
                smb -> "smb"
                else -> "none"
            }
            return "$food-$trend-$insulin-$history"
        }
    }

    // Diagnostic only. Neither commands nor WTRACE candidates ever read from the companion audit.
    private class WeightChecks(tokens: Set<String>, start: Long, causalFilter: Boolean) {
        val shadow = "WSHADOW" in tokens
        val trace = if ("WTRACE" in tokens) WeightTraceAudit(start, if (shadow) WeightTraceAudit(start) else null) else null
        val rounding = if ("WROUND" in tokens) RoundingAudit() else null
        val situations = if ("WCONTEXT" in tokens) SituationAudit("WEVENT" in tokens) else null

        init {
            require(!shadow || trace != null) { "WSHADOW needs WTRACE" }
            require("WEVENT" !in tokens || situations != null)
            require(rounding == null || ("WEVENT" in tokens && "WPAIR" in tokens))
            require(situations == null || shadow) { "WCONTEXT requires WTRACE and WSHADOW" }
            require(trace == null || causalFilter && tokens.none { it.startsWith("PBFIT_") }) {
                "WTRACE requires LACAUSE and the baseline parabola"
            }
        }

        fun report() {
            trace?.report()
            situations?.report()
            rounding?.report(requireNotNull(situations))
        }
    }

    private class RoundingAudit {
        private val roundedAudit = WeightTraceAudit(0L)
        private val follow = SituationAudit(episodes = true, followOnly = true)
        private val counts = sortedMapOf<String, Int>()
        private fun add(key: String, n: Int = 1) { counts[key] = (counts[key] ?: 0) + n }
        fun count(key: String) = counts[key] ?: 0

        fun compare(
            weights: AisfWeights, baseIsf: Double, base: ProbeDecision, raw: Map<ProbeChange, Int>,
            sensitivity: (AisfWeights) -> Double, decision: (Double) -> ProbeDecision, eligible: Set<WeightProbe>,
            shadow: (AisfWeights) -> Double, mismatch: Boolean
        ): Boolean {
            add("checked")
            val group = if (mismatch) "blocked" else "accepted"
            fun result(reason: String): Boolean {
                add("$group-$reason")
                return mismatch && reason == "exact"
            }
            // Do not attribute engine nondeterminism, invalid numbers or a different input to rounding.
            val cache = mutableMapOf<Double, ProbeDecision>()
            fun command(value: Double) = cache.getOrPut(value) { decision(value) }
            fun rounded(value: Double): Double {
                check(value.isFinite() && value > 0.0)
                return Math.round(value * 10.0) / 10.0
            }
            var identical = true
            val inputs = mutableMapOf(weights to rounded(baseIsf))
            val normalized = try {
                base.requireSameAs(command(baseIsf))
                val ref = inputs.getValue(weights)
                check(ref.isFinite() && ref > 0)
                roundedAudit.probe(weights, ref, command(ref), { trial ->
                    rounded(sensitivity(trial)).also { inputs[trial] = it }
                }, ::command, eligible, { trial ->
                    val other = shadow(trial)
                    if (inputs.getValue(trial) != other) identical = false
                    other
                })
            } catch (_: WeightModelMismatch) {
                return result("different")
            }
            if (!identical) return result("commandsOnly")
            if (normalized != raw) return result("effectChanged")
            return result("exact")
        }

        fun observe(frame: WeightFrame, context: DecisionContext, strict: SituationAudit, equivalent: Boolean) {
            val before = strict.total("stop-shadow-command-mismatch")
            strict.observe(frame, context)
            val lost = strict.total("stop-shadow-command-mismatch") - before
            if (equivalent) {
                check(frame.blocked == "shadow-command-mismatch" && frame.effects.isEmpty())
                add("exactStops", lost)
            } else add("otherStops", lost)
            follow.observe(frame, context, equivalent)
        }

        fun report(strict: SituationAudit) {
            check(count("exactStops") + count("otherStops") == strict.total("stop-shadow-command-mismatch"))
            check(follow.total("started") == strict.total("started"))
            check(follow.eventsFor("total") == strict.eventsFor("total"))
            check(follow.eventsFor("uncovered") <= strict.eventsFor("uncovered"))
            println("AIMI audit WROUND v1 " + counts.entries.joinToString(" ") { "${it.key}=${it.value}" })
            follow.report()
        }
    }

    @Test
    fun `rounding audit keeps the strict veto and forbids new starts on mismatches`() {
        val w = AisfWeights(min = 0.65)
        val audit = RoundingAudit()
        val key = WeightProbe.PP
        val up = ProbeChange(key, true)
        fun command(x: Double) = ProbeDecision(if (x > 100.0) 0.025 else 0.0, 0.1)
        fun run(raw: Map<ProbeChange, Int>, shadow: (AisfWeights) -> Double) =
            audit.compare(w, 100.04, command(100.04), raw, { 100.04 }, ::command, setOf(key), shadow, true)
        assertEquals(true, run(emptyMap()) { 100.0 })
        assertEquals(false, run(mapOf(up to 1)) { 100.0 })
        assertEquals(false, run(emptyMap()) { if (it.pp > w.pp) 99.9 else 100.0 })
        assertEquals(false, run(emptyMap()) { if (it.pp < w.pp) 101.0 else 100.0 })
        assertEquals(false, run(emptyMap()) { Double.NaN })
        assertEquals(1, audit.count("blocked-exact"))
        assertEquals(1, audit.count("blocked-commandsOnly"))
        assertEquals(1, audit.count("blocked-effectChanged"))
        assertEquals(2, audit.count("blocked-different"))
        val ctx = DecisionContext(0.5, 0.01, 0.0, 0.0, 0.0, 0.0, 0L, false, false, true,
            false, false, false, false, false, false, 100.0)
        for (intervention in listOf(false, true)) {
            val strict = SituationAudit(true)
            val follow = SituationAudit(true, true)
            for (i in 0..12) {
                val frame = WeightFrame(i * 300_000L, if (i == 12) 65.0 else 105.0, listOf(100.0),
                    if (i == 5) "shadow-command-mismatch" else null, if (i == 0) mapOf(up to 1) else emptyMap())
                val step = ctx.copy(newMeal = intervention && i == 7)
                strict.observe(frame, step)
                follow.observe(frame, step, i == 5)
            }
            assertEquals(1, strict.total("stop-shadow-command-mismatch"))
            assertEquals(0, strict.total("complete"))
            assertEquals(1, follow.total("started"))
            assertEquals(if (intervention) 0 else 1, follow.total("context-hit"))
            assertEquals(if (intervention) 1 else 0, follow.eventsFor("uncovered"))
        }
    }

    private class SituationAudit(private val episodes: Boolean = false, private val followOnly: Boolean = false) {
        private data class Window(
            val time: Long, val profile: List<Double>, val key: String, val lowRisk: Boolean,
            val trendRisk: Boolean, var low: Boolean = false
        )

        private val pending = ArrayDeque<Window>()
        private val totals = sortedMapOf<String, Int>()
        private val outcomes = sortedMapOf<String, MutableMap<String, Int>>()
        private var previous: Long? = null

        private fun count(key: String) {
            totals[key] = (totals[key] ?: 0) + 1
        }

        fun total(key: String) = totals[key] ?: 0

        // Count a new filtered low only after three consecutive, fresh non-low readings.
        // Do not infer independence from multiple decisions preceding the same crossing.
        private var recovered = 0
        private val events = sortedMapOf<String, Int>()
        fun eventsFor(key: String) = events[key] ?: 0

        private fun crossing(bg: Double?, gap: Boolean, context: DecisionContext): Boolean {
            if (gap) recovered = 0
            if (bg == null || !bg.isFinite() || bg <= 0 || context.unreliable || context.sensorAge != 0L) {
                recovered = 0
                return false
            }
            val first = bg < 70 && recovered == 3
            recovered = if (bg < 70) 0 else minOf(3, recovered + 1)
            return first
        }

        private fun episode(windows: List<Window>) {
            fun add(key: String) { events[key] = eventsFor(key) + 1 }
            add("total")
            if (windows.isEmpty()) {
                add("uncovered")
                return
            }
            val settings = windows.map { it.key.substringBefore(' ') }.distinct()
            val key = settings.singleOrNull() ?: "mixed"
            add("$key-count")
            if (windows.any { it.trendRisk }) add("$key-trend")
            if (windows.any { it.lowRisk }) add("$key-context")
            if (windows.any { it.trendRisk || (it.lowRisk && !it.key.startsWith("MAX ")) }) add("$key-filter")
        }

        private fun finish(window: Window, reason: String?) {
            val result = outcomes.getValue(window.key)
            fun record(name: String) {
                result[name] = (result[name] ?: 0) + 1
            }
            if (reason != null) {
                count("censored")
                count("stop-$reason")
                record("censored")
                return
            }
            count("complete")
            record("complete")
            if (window.low) record("low")
            for ((method, predicted) in listOf("context" to window.lowRisk, "trend" to window.trendRisk)) {
                val outcome = when {
                    predicted && window.low -> "hit"
                    predicted -> "false"
                    window.low -> "miss"
                    else -> "clear"
                }
                count("$method-$outcome")
                record("$method-$outcome")
            }
        }

        fun observe(frame: WeightFrame, context: DecisionContext, equivalent: Boolean = false) {
            require(!equivalent || (followOnly && frame.blocked == "shadow-command-mismatch" && frame.effects.isEmpty()))
            val gap = previous?.let { frame.time - it != 300_000L } == true
            previous = frame.time
            val bg = frame.bg
            val invalid = context.exclusion() ?: when {
                bg == null || !bg.isFinite() || bg <= 0 -> "sensor"
                frame.treatmentAfterNewLow -> "rescue"
                else -> frame.blocked
            }
            val eligible = if (episodes && crossing(bg, gap, context)) mutableListOf<Window>() else null
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val window = iterator.next()
                val reason = when {
                    gap -> "gap"
                    window.profile != frame.profile -> "profile"
                    invalid == "rescue" && frame.treatmentAfterNewLow && frame.blocked == null &&
                        bg != null && bg < 70 && !context.newMeal && !context.correction -> null
                    equivalent && invalid == "shadow-command-mismatch" -> null
                    else -> invalid
                }
                if (reason == null) {
                    eligible?.add(window)
                    window.low = window.low || requireNotNull(bg) < 70
                    if (!window.low && frame.time - window.time < 3_600_000L) continue
                }
                finish(window, reason)
                iterator.remove()
            }
            if (eligible != null) episode(eligible)
            count("seen")
            val settings = frame.effects.keys.map { it.setting }.distinct()
            val block = when {
                invalid != null -> invalid
                bg == null || bg !in 70.0..180.0 -> "outside"
                context.manual && !context.meal -> "manual"
                settings.isEmpty() -> "no-effect"
                settings.size != 1 || frame.effects.values.any { it !in listOf(-1, 1) } -> "ambiguous"
                else -> null
            }
            if (block != null) {
                count("skip-$block")
                return
            }
            val glucose = requireNotNull(bg)
            // Research comparison. Never feed an estimate back to the controller.
            val trendRisk = glucose + 12 * context.shortDelta < 70
            val pressure = minOf(context.iob, 60 * context.activity).coerceAtLeast(0.0) * context.profileIsf
            val risk = trendRisk || glucose - pressure < 70
            val key = "${settings.single()} ${context.situation()}"
            outcomes.getOrPut(key) { sortedMapOf() }
            pending.addLast(Window(frame.time, frame.profile, key, risk, trendRisk))
            count("started")
        }

        fun report() {
            while (pending.isNotEmpty()) finish(pending.removeFirst(), "end")
            check(total("started") == total("complete") + total("censored"))
            check(total("seen") == total("started") + totals.filterKeys { it.startsWith("skip-") }.values.sum())
            for (method in listOf("trend", "context")) {
                check(listOf("hit", "miss", "false", "clear").sumOf { total("$method-$it") } == total("complete"))
            }
            if (episodes) {
                check(eventsFor("total") == eventsFor("uncovered") + events.filterKeys { it.endsWith("-count") }.values.sum())
                val tag = if (followOnly) "WFOLLOW" else "WEVENT"
                println("AIMI audit $tag v1 " + (events + ("total" to eventsFor("total"))).entries.joinToString(" ") { "${it.key}=${it.value}" })
            }
            if (followOnly) {
                println("AIMI audit WFOLLOW totals " + totals.entries.joinToString(" ") { "${it.key}=${it.value}" })
                for ((key, rows) in outcomes.entries.groupBy { it.key.substringBefore(' ') }) {
                    val sums = sortedMapOf<String, Int>()
                    for ((_, values) in rows) for ((field, n) in values) sums[field] = (sums[field] ?: 0) + n
                    println("AIMI audit WFOLLOW group $key " + sums.entries.joinToString(" ") { "${it.key}=${it.value}" })
                }
                return
            }
            println("AIMI audit WCONTEXT totals " + totals.entries.joinToString(" ") { "${it.key}=${it.value}" })
            for ((key, values) in outcomes) {
                println("AIMI audit WCONTEXT $key " + values.entries.joinToString(" ") { "${it.key}=${it.value}" })
            }
        }
    }

    @Test
    fun `situations freeze predictions and censor competing events`() {
        val first = DecisionContext(0.5, 0.01, 0.0, 0.0, 0.0, 0.0, 0L, false, false, true,
            false, false, false, false, false, false, 100.0)
        val change = ProbeChange(WeightProbe.PP, true)
        fun run(intervention: DecisionContext = first, gap: Boolean = false, profile: Boolean = false): SituationAudit {
            val audit = SituationAudit()
            for (i in 0..12) {
                if (gap && i == 6) continue
                audit.observe(WeightFrame(i * 300_000L, if (i == 12) 65.0 else 105.0,
                    listOf(if (profile && i == 6) 110.0 else 100.0), null,
                    if (i == 0) mapOf(change to 1) else emptyMap()), if (i == 6) intervention else first)
            }
            return audit
        }
        val clean = run()
        assertEquals(1, clean.total("context-hit"))
        assertEquals(1, clean.total("trend-miss"))
        assertEquals(1, run(gap = true).total("stop-gap"))
        assertEquals(1, run(profile = true).total("stop-profile"))
        for (event in listOf(first.copy(correction = true), first.copy(newMeal = true), first.copy(treatment = true),
            first.copy(exercise = true), first.copy(illness = true), first.copy(unreliable = true),
            first.copy(cob = 2.0), first.copy(sensorAge = 60_000L), first.copy(iob = Double.NaN))) {
            val audit = run(event)
            assertEquals(1, audit.total("censored"))
            assertEquals(0, audit.total("complete"))
        }
        assertEquals("absorbing-turn-active-both", first.copy(cob = 1.0, meal = true, manual = true,
            delta = -1.0, shortDelta = 1.0).situation())
    }

    @Test
    fun `episode audit counts one crossing and keeps censored lows visible`() {
        val ctx = DecisionContext(0.5, 0.01, 0.0, 0.0, 0.0, 0.0, 0L, false, false, true,
            false, false, false, false, false, false, 100.0)
        val audit = SituationAudit(true)
        fun tick(i: Int, bg: Double, setting: WeightProbe? = null, blocked: Boolean = false) {
            val effects = if (setting == null) emptyMap() else mapOf(ProbeChange(setting, true) to 1)
            audit.observe(WeightFrame(i * 300_000L, bg, listOf(100.0), null, effects), ctx.copy(exercise = blocked))
        }
        for (i in 0..2) tick(i, 105.0, WeightProbe.MAX)
        tick(3, 69.0)
        tick(4, 68.0)
        tick(5, 71.0)
        tick(6, 65.0)
        assertEquals(3, audit.total("context-hit"))
        assertEquals(1, audit.eventsFor("MAX-count"))
        assertEquals(1, audit.eventsFor("MAX-context"))
        assertEquals(0, audit.eventsFor("MAX-filter"))
        for (i in 7..9) tick(i, 100.0, if (i == 7) WeightProbe.PP else WeightProbe.MAX)
        tick(10, 69.0)
        assertEquals(1, audit.eventsFor("mixed-filter"))
        for (i in 11..13) tick(i, 100.0, WeightProbe.MAX)
        tick(14, 69.0, blocked = true)
        assertEquals(1, audit.eventsFor("uncovered"))
        for (i in 15..17) tick(i, 100.0)
        tick(19, 69.0)
        assertEquals(3, audit.eventsFor("total"))
    }

    // These are diagnostic candidates. A paired closed-loop safety test is a separate requirement.
    private class WeightTraceAudit(private val start: Long, val beforeShadow: WeightTraceAudit? = null) {
        private val history = ArrayDeque<WeightFrame>()
        private val counts = mutableMapOf<String, Int>()
        private val days = mutableMapOf<ProbeChange, MutableSet<Long>>()
        private val sensitivityCounts = mutableMapOf<WeightProbe, Int>()
        private val decisionCounts = mutableMapOf<WeightProbe, Int>()
        private var failure: Exception? = null

        fun fail(ex: Exception) {
            if (failure == null) failure = ex
        }

        private fun count(reason: String) {
            counts[reason] = (counts[reason] ?: 0) + 1
        }

        fun observe(frame: WeightFrame, unchecked: WeightFrame? = null) {
            beforeShadow?.observe(unchecked ?: frame)
            val previous = history.lastOrNull()
            while (history.firstOrNull()?.let { frame.time - it.time > 120 * 60_000L } == true) {
                history.removeFirst()
            }
            history.addLast(frame)
            val direction = when {
                previous?.bg == null || frame.bg == null -> return
                previous.bg >= 70 && frame.bg < 70 -> -1
                previous.bg <= 180 && frame.bg > 180 -> 1
                else -> return
            }
            count("crossings")
            if (history.size != 25 || history.zipWithNext().any { (a, b) -> b.time - a.time != 5 * 60_000L }) {
                count("incomplete-window")
                return
            }
            val blocked = history.mapNotNull { it.blocked }.toMutableSet()
            if (history.dropLast(1).any { it.treatmentAfterNewLow } || direction > 0 && frame.treatmentAfterNewLow) {
                blocked.add("hypo-treatment")
            }
            if (blocked.isNotEmpty()) {
                blocked.forEach { count("blocked-$it") }
                count("blocked-context")
                return
            }
            if (history.any { it.profile != frame.profile }) {
                count("profile-change")
                return
            }
            val effects = history.filter { frame.time - it.time >= 15 * 60_000L }.flatMap { it.effects.entries }
                .groupBy({ it.key }, { it.value })
            val supported = effects.filterValues { direction in it }
            if (supported.size != 1 || effects.values.any { 2 in it }) {
                count(if (supported.isEmpty()) "no-effect" else "ambiguous")
                return
            }
            val (change, effectsForChange) = supported.entries.single()
            if (-direction in effectsForChange) {
                count("direction-conflict")
                return
            }
            count("unique-episode")
            days.getOrPut(change) { mutableSetOf() }.add((frame.time - start) / 86_400_000)
        }

        fun probe(
            weights: AisfWeights, baseIsf: Double, base: ProbeDecision, sensitivity: (AisfWeights) -> Double,
            decision: (Double) -> ProbeDecision, eligible: Set<WeightProbe> = WeightProbe.entries.toSet(),
            shadow: ((AisfWeights) -> Double)? = null
        ): Map<ProbeChange, Int> {
            val changedIsf = mutableSetOf<WeightProbe>()
            val changedDecision = mutableSetOf<WeightProbe>()
            fun verifyShadow(trial: AisfWeights, expected: ProbeDecision) {
                val trialIsf = shadow?.invoke(trial) ?: return
                if (!trialIsf.isFinite() || trialIsf <= 0.0) throw WeightModelMismatch()
                expected.requireSameAs(decision(trialIsf))
            }
            verifyShadow(weights, base)
            val effects = buildMap {
                for (setting in eligible) {
                    val value = setting.value(weights)
                    for (up in listOf(false, true)) {
                        val candidate = (value + if (up) setting.step else -setting.step).coerceIn(setting.bounds)
                        if (abs(candidate - value) < 1e-8) continue
                        val trial = setting.set(weights, candidate)
                        val isf = sensitivity(trial)
                        check(isf.isFinite() && isf > 0.0) { "Invalid candidate ISF" }
                        val different = abs(isf - baseIsf) >= 1e-8
                        val proposed = if (different) decision(isf) else base
                        verifyShadow(trial, proposed)
                        if (different) changedIsf.add(setting)
                        val effect = proposed.effectFrom(base)
                        if (effect != 0) {
                            changedDecision.add(setting)
                            put(ProbeChange(setting, up), effect)
                        }
                    }
                }
            }
            // Only count evidence after every checked command has matched both calculations.
            changedIsf.forEach { sensitivityCounts[it] = (sensitivityCounts[it] ?: 0) + 1 }
            changedDecision.forEach { decisionCounts[it] = (decisionCounts[it] ?: 0) + 1 }
            return effects
        }

        fun candidate(setting: WeightProbe): ProbeChange? {
            val down = ProbeChange(setting, up = false)
            val up = ProbeChange(setting, up = true)
            val downDays = days[down].orEmpty()
            val upDays = days[up].orEmpty()
            val selected = when {
                downDays.size >= 3 && upDays.isEmpty() -> down
                upDays.size >= 3 && downDays.isEmpty() -> up
                else -> null
            }
            // Removing a disagreeing window must not turn a contested direction into a candidate.
            return selected?.takeIf { beforeShadow == null || beforeShadow.candidate(setting) == it }
        }

        fun report() {
            failure?.let { throw IllegalStateException("WTRACE audit failed", it) }
            println("AIMI audit WTRACE episodes: " + counts.toSortedMap().entries.joinToString(" ") { "${it.key}=${it.value}" })
            for (setting in WeightProbe.entries) {
                val down = days[ProbeChange(setting, up = false)].orEmpty().size
                val up = days[ProbeChange(setting, up = true)].orEmpty().size
                val direction = candidate(setting)?.let { if (it.up) "up" else "down" } ?: "withheld"
                println("AIMI audit WTRACE ${setting.name}: isfCycles=${sensitivityCounts[setting] ?: 0} " +
                    "decisionCycles=${decisionCounts[setting] ?: 0} downDays=$down upDays=$up diagnostic=$direction report-only")
            }
        }
    }

    private fun probeDecision(result: RT, temp: CurrentTemp, basal: Double): ProbeDecision {
        val duration = result.duration ?: temp.duration
        val rate = if (result.duration == null) temp.rate else result.rate ?: basal
        val minutesAtRate = duration.coerceIn(0, 5)
        return ProbeDecision(result.units ?: 0.0, (rate * minutesAtRate + basal * (5 - minutesAtRate)) / 60.0)
    }

    private fun observeWeightTrace(
        audit: WeightTraceAudit, row: JSONObject, tick: JSONObject, weights: AisfWeights, base: RT?,
        baseIsf: Double?, temp: CurrentTemp?, altered: Boolean, noisy: Boolean, mealUncertain: Boolean,
        treatmentAfterNewLow: Boolean, unexplainedRise: Boolean, basalSchedule: List<Double>,
        sensitivity: (AisfWeights, () -> Unit) -> Double, decide: (Double) -> RT,
        shadow: ((AisfWeights) -> Double)? = null,
        rounding: RoundingAudit? = null,
        observeContext: ((WeightFrame, Boolean) -> Unit)? = null
    ) {
        val time = row.getLong("t")
        val settings = tick.getJSONObject("prof")
        // The schedule is a setting. Its current hourly rate can change without a profile edit.
        // Each candidate command still uses the scheduled rate of its own cycle.
        val profile = listOf(settings.getDouble("isf"), settings.getDouble("ic"), settings.getDouble("target"),
            settings.getDouble("dia"), settings.getDouble("peak")) + basalSchedule + WeightProbe.entries.map { it.value(weights) }
        val bg = row.optDouble("lbg").takeIf { it.isFinite() }
        var blocked = when {
            bg == null || row.optBoolean("sensorGap") || row.optBoolean("falseLow") -> "sensor"
            noisy -> "noise"
            row.optBoolean("oldCannula") || row.optDouble("can", 0.0) >= 60.0 -> "cannula"
            row.optBoolean("illness") || row.optBoolean("activity") -> "conditions"
            row.optBoolean("afterHypo") && !treatmentAfterNewLow -> "hypo-treatment"
            row.optBoolean("manualCorrection") || row.optBoolean("afterManual") && !row.optBoolean("afterMeal") -> "manual-insulin"
            !tick.isNull("tt") -> "temp-target"
            mealUncertain -> "meal-uncertainty"
            unexplainedRise -> "unexplained-rise"
            altered -> "delivery-modifier"
            base == null || baseIsf == null || temp == null || !baseIsf.isFinite() || baseIsf <= 0.0 -> "unavailable"
            WeightProbe.entries.any { it.value(weights) !in it.bounds } -> "invalid-settings"
            else -> null
        }
        var effects = emptyMap<ProbeChange, Int>()
        var uncheckedEffects: Map<ProbeChange, Int>? = null
        var equivalent = false
        if (blocked == null && !treatmentAfterNewLow && base != null && baseIsf != null && temp != null) {
            var legacyBrake = false
            val sameIsf = sensitivity(weights) { legacyBrake = true }
            if (legacyBrake || !sameIsf.isFinite() || abs(sameIsf - baseIsf) > 1e-8) {
                blocked = "model-parity"
            } else {
                val basal = settings.getDouble("basal")
                val factor = settings.getDouble("isf") / baseIsf
                val eligible = WeightProbe.entries.filter {
                    when (it) {
                        WeightProbe.MIN -> abs(factor - weights.min) < 1e-8
                        WeightProbe.MAX -> abs(factor - weights.max) < 1e-8
                        else -> true
                    }
                }.toSet()
                val baseCommand = probeDecision(base, temp, basal)
                val probeSensitivity: (AisfWeights) -> Double = { candidate -> sensitivity(candidate) {} }
                val probeCommand: (Double) -> ProbeDecision = { probeDecision(decide(it), temp, basal) }
                try {
                    effects = audit.probe(weights, baseIsf, baseCommand, probeSensitivity, probeCommand, eligible, shadow)
                } catch (_: WeightModelMismatch) {
                    blocked = "shadow-command-mismatch"
                    uncheckedEffects = audit.beforeShadow?.probe(weights, baseIsf, baseCommand, probeSensitivity, probeCommand, eligible)
                }
                if (rounding != null) {
                    val raw = if (blocked == null) effects else requireNotNull(uncheckedEffects)
                    equivalent = rounding.compare(weights, baseIsf, baseCommand, raw, probeSensitivity,
                        probeCommand, eligible, requireNotNull(shadow), blocked != null)
                }
            }
        }
        val frame = WeightFrame(time, bg, profile, blocked, effects, treatmentAfterNewLow)
        observeContext?.invoke(frame, equivalent)
        audit.observe(frame, uncheckedEffects?.let { frame.copy(blocked = null, effects = it) })
    }

    @Test
    fun `weight trace finds each clean isolated setting and withholds on confounders`() {
        val start = 1_000_000L
        val step = 5 * minute
        val dayMs = 24 * 60 * minute
        fun episode(audit: WeightTraceAudit, day: Int, effects: Map<ProbeChange, Int>, blocked: String? = null,
                    profileChanged: Boolean = false, missing: Boolean = false, high: Boolean = false) {
            for (i in 0..24) {
                if (missing && i == 8) continue
                val profile = if (profileChanged && i == 8) listOf(101.0) else listOf(100.0)
                val bg = if (i != 24) 120.0 else if (high) 190.0 else 65.0
                audit.observe(WeightFrame(start + day * dayMs + i * step, bg, profile,
                    blocked.takeIf { i == 10 }, effects.takeIf { i == 10 }.orEmpty()))
            }
        }
        for (setting in WeightProbe.entries) for (up in listOf(false, true)) {
            val change = ProbeChange(setting, up)
            val audit = WeightTraceAudit(start)
            for (day in 0..1) episode(audit, day, mapOf(change to -1))
            assertEquals(null, audit.candidate(setting))
            episode(audit, 2, mapOf(change to -1))
            assertEquals(change, audit.candidate(setting))
            episode(audit, 3, mapOf(ProbeChange(setting, !up) to 1), high = true)
            assertEquals(null, audit.candidate(setting))

            val reasons = listOf("sensor", "noise", "cannula", "conditions", "hypo-treatment", "manual-insulin",
                "temp-target", "meal-uncertainty", "unexplained-rise", "delivery-modifier", "unavailable", "model-parity", "invalid-settings")
            for (reason in reasons) {
                val negatives = WeightTraceAudit(start)
                for (day in 0..2) episode(negatives, day, mapOf(change to -1), blocked = reason)
                assertEquals(null, negatives.candidate(setting), "$setting with $reason")
            }
            val competitor = ProbeChange(WeightProbe.entries.first { it != setting }, up = true)
            val both = WeightTraceAudit(start)
            val profileChanged = WeightTraceAudit(start)
            val gap = WeightTraceAudit(start)
            val mixed = WeightTraceAudit(start)
            for (day in 0..2) {
                episode(both, day, mapOf(change to -1, competitor to -1))
                episode(profileChanged, day, mapOf(change to -1), profileChanged = true)
                episode(gap, day, mapOf(change to -1), missing = true)
                episode(mixed, day, mapOf(change to -1, competitor to 2))
            }
            for (ambiguous in listOf(both, profileChanged, gap, mixed)) assertEquals(null, ambiguous.candidate(setting))
        }
    }

    @Test
    fun `only proven same-onset treatment is ignored for the current new low`() {
        val change = ProbeChange(WeightProbe.PP, up = false)
        val start = 1_000_000L
        fun outcome(treatmentIndex: Int, sensorIssue: Boolean): ProbeChange? {
            val audit = WeightTraceAudit(start)
            for (day in 0..2) for (i in 0..24) {
                val time = start + day * 86_400_000L + i * 5 * minute
                audit.observe(WeightFrame(time, if (i == 24) 65.0 else 120.0, listOf(100.0),
                    "sensor".takeIf { sensorIssue && i == 24 }, mapOf(change to -1).takeIf { i == 10 }.orEmpty(),
                    treatmentAfterNewLow = i == treatmentIndex))
            }
            return audit.candidate(WeightProbe.PP)
        }
        assertEquals(change, outcome(treatmentIndex = 24, sensorIssue = false))
        assertEquals(null, outcome(treatmentIndex = 19, sensorIssue = false))
        assertEquals(null, outcome(treatmentIndex = 24, sensorIssue = true))
    }

    @Test
    fun `weight trace distinguishes ISF changes masked by delivery and checks legal bounds`() {
        val audit = WeightTraceAudit(0)
        val base = ProbeDecision(0.0, 0.1)
        val seen = mutableSetOf<WeightProbe>()
        val original = AisfWeights()
        val effects = audit.probe(original, 100.0, base, { trial ->
            val changed = WeightProbe.entries.filter { it.value(trial) != it.value(original) }.single()
            check(changed.value(trial) in changed.bounds)
            seen.add(changed)
            99.0
        }, { base })
        assertEquals(WeightProbe.entries.toSet(), seen)
        assertEquals(emptyMap<ProbeChange, Int>(), effects)
        assertEquals(2, ProbeDecision(0.025, 0.0).effectFrom(base))
        assertEquals(-1, ProbeDecision(0.0, 0.0).effectFrom(base))
    }

    @Test
    fun `matching shadows keep isolated effects and disagreement blocks every setting`() {
        val original = AisfWeights(min = 0.65)
        val quiet = ProbeDecision(0.0, 0.1)
        val audit = WeightTraceAudit(0)
        fun command(isf: Double) = ProbeDecision(if (isf < 100.0) 0.025 else 0.0, quiet.nextBasal)

        for (setting in WeightProbe.entries) {
            val value = setting.value(original)
            val gate = setOf(setting)
            val up = ProbeChange(setting, up = true)
            fun moved(trial: AisfWeights) = if (setting.value(trial) > value) 90.0 else 100.0
            assertEquals(mapOf(up to 1), audit.probe(original, 100.0, quiet, ::moved, ::command, gate, ::moved))
            // A shadow can find an effect where the original calculation found none.
            assertThrows(WeightModelMismatch::class.java) {
                audit.probe(original, 100.0, quiet, { 100.0 }, ::command, gate, ::moved)
            }
        }
        assertThrows(WeightModelMismatch::class.java) {
            quiet.requireSameAs(ProbeDecision(Double.NaN, 0.1))
        }
    }

    @Test
    fun `weight shadow checks short average PP and configured predicted minimum brake`() {
        val times = LongArray(62) { it * minute }
        val now = times.last()
        val tick = JSONObject().put("prof", JSONObject().put("isf", 100.0).put("target", 100.0))
        val neutral = AisfWeights(acce = 0.0, brake = 0.0, lower = 0.0, higher = 0.0, pp = 0.0,
            dura = 0.0, min = 0.3, max = 3.0)
        fun samples(value: (Int) -> Double) = times.mapIndexed { i, t ->
            GV(timestamp = t, raw = null, value = value(i), trendArrow = TrendArrow.NONE,
                noise = null, sourceSensor = SourceSensor.UNKNOWN)
        }
        fun signal(bg: Double, delta: Double, shortDelta: Double) = GlucoseStatusAIMI(
            glucose = bg, noise = 0.0, delta = delta, shortAvgDelta = shortDelta, longAvgDelta = 0.0, date = now
        )
        val mealTrace = samples { i ->
            when (times.lastIndex - i) {
                5 -> 145.0
                10 -> 165.0
                15 -> 172.0
                else -> 155.0
            }
        }
        val meal = neutral.copy(pp = 0.04)
        check(autoIsf321Sens(mealTrace, times, now, tick, weights = meal) < 100.0)
        assertEquals(100.0, autoIsf321Sens(mealTrace, times, now, tick, weights = meal, appSignal = signal(155.0, 10.0, -3.0)))
        val turn = samples { i ->
            val x = (times[i] - now) / (5.0 * minute)
            105.0 - 5.0 * x + 0.5 * x * x
        }
        val brakeLow = neutral.copy(brake = 0.2)
        val brakeHigh = neutral.copy(brake = 0.6)
        assertEquals(autoIsf321Sens(turn, times, now, tick, weights = brakeLow),
            autoIsf321Sens(turn, times, now, tick, weights = brakeHigh))
        assertEquals(125.0, autoIsf321Sens(turn, times, now, tick, weights = brakeLow, appSignal = signal(105.0, -5.0, -5.0)))
        assertEquals(250.0, autoIsf321Sens(turn, times, now, tick, weights = brakeHigh, appSignal = signal(105.0, -5.0, -5.0)))
    }

    @Test
    fun `a shadow mismatch cannot hide a conflicting repeat`() {
        val setting = WeightProbe.PP
        val proposed = ProbeChange(setting, up = true)
        val reference = WeightTraceAudit(0)
        val audit = WeightTraceAudit(0, reference)
        for (day in 0..3) {
            val conflicting = day == 3
            for (cycle in 0..24) {
                val time = day * 86_400_000L + cycle * 5 * minute
                val bg = if (cycle < 24) 120.0 else if (conflicting) 185.0 else 65.0
                val effects = if (cycle != 10) emptyMap() else if (conflicting)
                    mapOf(ProbeChange(setting, up = false) to 1) else mapOf(proposed to -1)
                val original = WeightFrame(time, bg, listOf(100.0), null, effects)
                if (conflicting && cycle == 10) {
                    audit.observe(original.copy(blocked = "shadow-command-mismatch", effects = emptyMap()), original)
                } else audit.observe(original)
            }
            val expected = proposed.takeIf { day == 2 }
            assertEquals(expected, reference.candidate(setting))
            assertEquals(expected, audit.candidate(setting))
        }
    }

    @Test
    fun `all eight replay settings can change or be masked by the basal engine`() {
        data class Signal(val target: Double, val bg: Double, val slope: Double, val curve: Double)
        data class Case(val original: AisfWeights, val trial: AisfWeights, val visible: Signal, val masked: Signal)
        val neutral = AisfWeights(
            acce = 0.0, brake = 0.0, lower = 0.0, higher = 0.0, pp = 0.0, dura = 0.0, min = 0.3, max = 3.0
        )
        val cases = mapOf(
            WeightProbe.ACCE to Case(neutral, neutral.copy(acce = 0.4), Signal(90.0, 95.0, 0.0, 0.2), Signal(90.0, 85.0, -4.0, -0.15)),
            WeightProbe.BRAKE to Case(neutral, neutral.copy(brake = 0.6), Signal(90.0, 85.0, 3.0, 0.2), Signal(90.0, 85.0, -4.0, 0.2)),
            WeightProbe.PP to Case(neutral, neutral.copy(pp = 0.04), Signal(90.0, 108.0, 3.0, -0.15), Signal(90.0, 108.0, 0.0, -0.15)),
            WeightProbe.DURA to Case(neutral, neutral.copy(dura = 0.5), Signal(90.0, 108.0, -4.0, -0.15), Signal(90.0, 95.0, -4.0, -0.15)),
            WeightProbe.LOWER to Case(neutral, neutral.copy(lower = 0.6), Signal(90.0, 95.0, 0.0, -0.15), Signal(90.0, 85.0, -4.0, -0.15)),
            WeightProbe.HIGHER to Case(neutral, neutral.copy(higher = 0.4), Signal(90.0, 120.0, 0.0, -0.15), Signal(90.0, 120.0, -4.0, -0.15)),
            WeightProbe.MIN to Case(neutral.copy(lower = 2.0), neutral.copy(lower = 2.0, min = 0.65),
                Signal(150.0, 145.0, 0.0, 0.2), Signal(90.0, 85.0, -4.0, -0.15)),
            WeightProbe.MAX to Case(neutral.copy(higher = 1.0), neutral.copy(higher = 1.0, max = 1.2),
                Signal(90.0, 145.0, -4.0, -0.15), Signal(90.0, 170.0, 0.0, -0.15))
        )
        assertEquals(WeightProbe.entries.toSet(), cases.keys)
        val times = LongArray(62) { it * minute }
        val now = times.last()
        val meta = JSONObject().put("maxIob", 3.0).put("maxBasal", 4.0)
            .put("smbInterval", 5).put("maxSmbMin", 45).put("maxUamSmbMin", 45).put("lgs", 65.0)
        val points = Array(48) { k ->
            val t = now + k * 5 * minute
            IobTotal(time = t, iob = 0.1, activity = 0.001, lastBolusTime = 0L,
                iobWithZeroTemp = IobTotal(time = t, iob = 0.0, activity = 0.0))
        }
        val chain = Chained(points, 0.0, 0.0, 0.0, 0.0, CurrentTemp(duration = 0, rate = 0.5, minutesrunning = 0))
        val engine = DetermineBasalAutoISF(mockk(relaxed = true))
        for ((key, case) in cases) for ((expectChange, signal) in listOf(true to case.visible, false to case.masked)) {
            val tick = JSONObject()
                .put("prof", JSONObject().put("isf", 100.0).put("target", signal.target).put("basal", 0.5).put("ic", 20.0))
                .put("carbs3h", 0.0).put("cob", 0.0).put("lastCarb", 0L)
            val readings = times.map {
                val x = (it - now) / (5.0 * minute)
                GV(timestamp = it, raw = null, value = signal.bg + signal.slope * x + signal.curve * x * x,
                    trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
            }
            val baseIsf = autoIsf321Sens(readings, times, now, tick, weights = case.original)
            val trialIsf = autoIsf321Sens(readings, times, now, tick, weights = case.trial)
            check(abs(baseIsf - trialIsf) > 1e-8) { "$key did not change replay ISF in this fixture" }
            val delta = signal.bg - readings[readings.size - 6].value
            val gs = GlucoseStatusAIMI(glucose = signal.bg, noise = 0.0, delta = delta,
                shortAvgDelta = delta, longAvgDelta = delta, date = now)
            fun decision(isf: Double) = probeDecision(
                runTickAutoIsf(engine, tick, meta, now, chain, gs, true, liveVs = isf), chain.temp, 0.5
            )
            assertEquals(expectChange, decision(trialIsf).effectFrom(decision(baseIsf)) != 0, key.name)
        }
    }

    @Test
    fun `one probe step identifies each isolated command in scripted windows`() {
        data class Case(val setting: WeightProbe, val bg: Double, val slope: Double = 0.0, val curve: Double = 0.0,
                        val iob: Double = 0.1, val target: Double = 90.0, val up: Boolean = true, val direction: Int = -1)
        val cases = listOf(
            Case(WeightProbe.ACCE, 90.0, 5.0, 0.6, 0.125),
            Case(WeightProbe.BRAKE, 114.0, -4.0, -0.15, 0.125),
            Case(WeightProbe.PP, 100.0, 10.0, iob = 0.7, direction = 1),
            Case(WeightProbe.DURA, 101.0, curve = 0.2),
            Case(WeightProbe.LOWER, 89.0, iob = 0.125),
            Case(WeightProbe.HIGHER, 119.0, 5.0, iob = 0.7),
            Case(WeightProbe.MIN, 98.0, target = 100.0, direction = 1),
            Case(WeightProbe.MAX, 126.0, 3.0, -0.15, up = false)
        )
        assertEquals(WeightProbe.entries.toSet(), cases.map { it.setting }.toSet())
        val baseline = AisfWeights(acce = 0.0, brake = 0.0, lower = 0.0, higher = 0.0, pp = 0.0,
            dura = 0.0, min = 0.3, max = 3.0)
        val basal = 0.5
        val schedule = List(24) { basal }
        val meta = JSONObject().put("maxIob", 3.0).put("maxBasal", 4.0)
            .put("smbInterval", 5).put("maxSmbMin", 45).put("maxUamSmbMin", 45).put("lgs", 65.0)
        val temp = CurrentTemp(duration = 0, rate = basal, minutesrunning = 0)
        val engine = DetermineBasalAutoISF(mockk(relaxed = true))
        for (case in cases) {
            val weights = when (case.setting) {
                WeightProbe.HIGHER -> baseline.copy(higher = 0.05)
                WeightProbe.MIN -> baseline.copy(lower = 2.0, min = 0.8)
                WeightProbe.MAX -> baseline.copy(higher = 0.50, max = 1.10)
                else -> baseline
            }
            val audit = WeightTraceAudit(0, WeightTraceAudit(0))
            val sensorConfounded = WeightTraceAudit(0, WeightTraceAudit(0))
            val disagreement = WeightTraceAudit(0, WeightTraceAudit(0))
            val trials = listOf(audit, sensorConfounded, disagreement)
            val expected = ProbeChange(case.setting, case.up)
            val profile = JSONObject().put("isf", 100.0).put("ic", 20.0).put("target", case.target)
                .put("dia", 5.0).put("peak", 45.0).put("basal", basal)
            val tick = JSONObject().put("prof", profile).put("carbs3h", 0.0).put("cob", 0.0).put("lastCarb", 0L)
            val profileSignature = listOf(100.0, 20.0, case.target, 5.0, 45.0) + schedule + WeightProbe.entries.map { it.value(weights) }
            for (day in 1..3) {
                // Only the command at cycle 10 comes from the basal engine. The crossings are scripted to test attribution logic.
                for (cycle in 0..24) {
                    val now = day * 86_400_000L + cycle * 5 * minute
                    if (cycle != 10) {
                        val bg = if (cycle < 24) 110.0 else if (case.direction < 0) 65.0 else 185.0
                        val frame = WeightFrame(now, bg, profileSignature, null)
                        trials.forEach { it.observe(frame) }
                        continue
                    }
                    val times = LongArray(62) { now - (61 - it) * minute }
                    val readings = times.map {
                        val x = ((it - now) / (5.0 * minute)).coerceAtLeast(-3.0)
                        GV(timestamp = it, raw = null, value = case.bg + case.slope * x + case.curve * x * x,
                            trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
                    }
                    val delta = case.bg - readings[readings.size - 6].value
                    val avgDelta = (case.bg - readings[readings.size - 16].value) / 3.0
                    val gs = GlucoseStatusAIMI(glucose = case.bg, noise = 0.0, delta = delta,
                        shortAvgDelta = avgDelta, longAvgDelta = avgDelta, date = now)
                    val points = Array(48) { k ->
                        val time = now + k * 5 * minute
                        IobTotal(time = time, iob = case.iob, activity = 0.001, lastBolusTime = 0L,
                            iobWithZeroTemp = IobTotal(time = time, iob = 0.0, activity = 0.0))
                    }
                    val chain = Chained(points, 0.0, 0.0, 0.0, 0.0, temp)
                    val baseIsf = autoIsf321Sens(readings, times, now, tick, weights = weights)
                    fun decide(isf: Double) = runTickAutoIsf(engine, tick, meta, now, chain, gs, true, liveVs = isf)
                    val base = decide(baseIsf)
                    for (trial in trials) {
                        fun shadow(w: AisfWeights) = if (trial === disagreement) Double.NaN
                            else autoIsf321Sens(readings, times, now, tick, weights = w, appSignal = gs)
                        observeWeightTrace(trial, JSONObject().put("t", now).put("lbg", case.bg), tick, weights,
                            base, baseIsf, temp, altered = false, noisy = trial === sensorConfounded, mealUncertain = false,
                            treatmentAfterNewLow = false, unexplainedRise = false, basalSchedule = schedule,
                            sensitivity = { w, legacy -> autoIsf321Sens(readings, times, now, tick, weights = w, onLegacyBrake = legacy) },
                            decide = ::decide, shadow = ::shadow)
                    }
                }
                val diagnosed = WeightProbe.entries.mapNotNull(audit::candidate)
                val expectedCandidates = if (day == 3) listOf(expected) else emptyList()
                assertEquals(expectedCandidates, diagnosed, case.setting.name)
                assertEquals(expectedCandidates, WeightProbe.entries.mapNotNull(requireNotNull(disagreement.beforeShadow)::candidate))
                check(WeightProbe.entries.none { sensorConfounded.candidate(it) != null }) { "${case.setting} with a sensor issue" }
                check(WeightProbe.entries.none { disagreement.candidate(it) != null }) { "${case.setting} with a shadow mismatch" }
            }
        }
    }

    /** AutoISF weights of the model loop, changed by the W..._<x> tokens (lab only). */
    private data class AisfWeights(
        val acce: Double = 0.1, val brake: Double = 0.20, val lower: Double = 0.15, val higher: Double = 0.1,
        val pp: Double = 0.01, val dura: Double = 0.5, val min: Double = 0.3, val max: Double = 1.2
    )
    private var aw = AisfWeights()

    @Test
    fun `replay recorded cycles through AIMI`() {
        val inPath = System.getenv("AIMI_REPLAY_IN")
        val outPath = System.getenv("AIMI_REPLAY_OUT")
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank(), "no replay input given")
        val learn = System.getenv("AIMI_REPLAY_LEARN") == "1"
        // Two passes: the first one only teaches the learners, the second one (16 days later, same
        // time of day) starts with what they learned and is the one written out.
        val passes = System.getenv("AIMI_REPLAY_PASSES")?.toIntOrNull()?.coerceIn(1, 2) ?: 1
        // Learner files live in a fresh folder of this run, kept between the passes.
        val storageDir = Files.createTempDirectory("aimi-replay").toFile()
        val prefsAll = System.getenv("AIMI_REPLAY_PREFS").orEmpty()
        if (prefsAll.contains("SYNTH")) {
            val data = JSONObject(GZIPInputStream(File(inPath!!).inputStream()).bufferedReader().readText())
            synthetic(data, outPath!!, prefsAll)
            println("AIMI replay: pass 1 of 1 done")
            return
        }
        for (pass in 0 until passes) {
            val data = JSONObject(GZIPInputStream(File(inPath!!).inputStream()).bufferedReader().readText())
            if (pass > 0) shiftTimes(data, pass * 16 * 86_400_000L)
            replayOnce(data, storageDir, outPath!!, learn)
            println("AIMI replay: pass ${pass + 1} of $passes done")
        }
    }

    /** Moves every time in the input by [by] ms. */
    private fun shiftTimes(data: JSONObject, by: Long) {
        for (name in listOf("bg", "boluses", "carbs", "temps")) {
            val a = data.getJSONArray(name)
            for (k in 0 until a.length()) a.getJSONArray(k).let { it.put(0, it.getLong(0) + by) }
        }
        val ticks = data.getJSONArray("ticks")
        for (k in 0 until ticks.length()) {
            val t = ticks.getJSONObject(k)
            t.put("t", t.getLong("t") + by)
            t.getJSONObject("gs").let { it.put("t", it.getLong("t") + by) }
            if (t.getLong("lastBolus") > 0) t.put("lastBolus", t.getLong("lastBolus") + by)
            if (t.getLong("lastCarb") > 0) t.put("lastCarb", t.getLong("lastCarb") + by)
        }
    }

    private fun replayOnce(data: JSONObject, storageDir: File, outPath: String, learn: Boolean) {
        val meta = data.getJSONObject("meta")
        val history = readHistory(data)
        val prefsText = System.getenv("AIMI_REPLAY_PREFS").orEmpty()
        // LOOP_MIN_<n>: the loop runs every n minutes (AAPS: 5). Extra cycles copy the inputs of the cycle before.
        val loopMin = Regex("LOOP_MIN_([0-9]+)").find(prefsText)?.groupValues?.get(1)?.toLong()
        // AISF_LIVE: AutoISF 3.2.1 works out its ISF factor from the model glucose (else: the factor AAPS logged).
        val aisfLive = prefsText.contains("AISF_LIVE")
        val ticks = loopMin?.let { expandTicks(data.getJSONArray("ticks"), it) } ?: data.getJSONArray("ticks")

        var now = ticks.getJSONObject(0).getLong("t")
        // Every AIMI timer and learner window follows the replayed time.
        AimiReplayClock.override = { now }
        val prefs = preferences(meta)
        mockkStatic(Environment::class)
        every { Environment.getExternalStorageDirectory() } returns storageDir
        val appContext = mockk<Context>(relaxed = true) { every { getExternalFilesDir(any()) } returns storageDir }
        val storage = AimiStorageHelper(appContext, mockk(relaxed = true))
        val harness = DetermineBasalAimiScenarioTestHarness(
            now = now,
            preferences = prefs,
            trajectoryGuard = mockk(relaxed = true),
            autodriveGater = mockk(relaxed = true),
            autodriveEngine = mockk(relaxed = true),
            physioAdapter = mockk(relaxed = true),
            basalNeuralLearner = if (learn) BasalNeuralLearner(appContext, prefs, storage, mockk(relaxed = true))
            else mockk<BasalNeuralLearner>(relaxed = true) {
                // Neutral answer: no learned basal change (the learners are off in this replay).
                every { getUniversalBasalDecision(any(), any(), any(), any(), any(), any(), any()) } returns
                    BasalNeuralLearner.UniversalBasalDecision(1.0, 1.0, BasalNeuralLearner.BasalMultiplierSource.DISABLED, 0.7, 1.3)
            },
            pumpCapabilityValidator = PumpCapabilityValidator(),
            dynamicBasalController = DynamicBasalController(mockk(relaxed = true)),
            wCycleFacade = mockk<WCycleFacade>(relaxed = true) { every { getIcMultiplier() } returns 1.0 },
        )
        // Real basal decision parts; learners and context give their neutral value (a relaxed mock would say 0).
        val adaptiveBasal = AIMIAdaptiveBasal(mockk(relaxed = true), mockk(relaxed = true))
        harness.engine.basalDecisionEngine = BasalDecisionEngine(mockk(relaxed = true), adaptiveBasal, BasalPlanner(adaptiveBasal, mockk(relaxed = true)))
        // The harness mocks the storage root again: point it back at this run's folder.
        every { Environment.getExternalStorageDirectory() } returns storageDir
        harness.engine.storageHelper = storage
        if (learn) {
            harness.engine.basalLearner = BasalLearner(appContext, mockk(relaxed = true), storage)
        } else {
            harness.engine.basalLearner = mockk(relaxed = true) { every { getMultiplier() } returns 1.0 }
            harness.engine.unifiedReactivityLearner = mockk(relaxed = true) { every { getCombinedFactor(any()) } returns 1.0 }
        }
        harness.engine.contextInfluenceEngine = mockk(relaxed = true) {
            every { computeInfluence(any(), any(), any(), any(), any()) } returns ContextInfluenceEngine.ContextInfluence.neutral()
        }
        every { harness.physioAdapter.getMultipliers(any(), any(), any(), any(), any()) } returns PhysioMultipliersMTR()
        val clock = mockk<DateUtil>(relaxed = true) { every { now() } answers { now } }
        harness.engine.dateUtil = clock
        stubDatabase(harness, history) { now }
        // Eva's own totals, read at each tick: the harness default is an adult 48 U/day.
        var tdd24 = 0.0
        var tdd7 = 0.0
        var below24 = 0.0
        harness.engine.tddCalculator = mockk(relaxed = true) {
            coEvery { calculate(any<Long>(), any<Boolean>()) } answers {
                LongSparseArray<TDD>().apply { put(now, TDD(timestamp = now, totalAmount = if (firstArg<Long>() <= 1L) tdd24 else tdd7)) }
            }
            coEvery { calculate(any<Long>(), any<Long>(), any<Boolean>()) } answers {
                LongSparseArray<TDD>().apply { put(now, TDD(timestamp = now, totalAmount = if (secondArg<Long>() <= 1L) tdd24 else tdd7)) }
            }
            coEvery { calculateDaily(any(), any()) } answers { TDD(timestamp = now, totalAmount = tdd24) }
            every { averageTDD(any()) } answers {
                val v = firstArg<LongSparseArray<TDD>?>()?.let { if (it.size() > 0) it.valueAt(0).totalAmount else null } ?: tdd24
                AverageTDD(TDD(timestamp = now, totalAmount = v), true)
            }
        }
        harness.engine.tirCalculator = mockk(relaxed = true) {
            every { averageTIR(any()) } answers { mockk<TIR>(relaxed = true) { every { belowPct() } returns below24 } }
        }
        // The recent glucose the safety checks read, newest first as the AAPS bucketed table is.
        harness.engine.glucoseStatusCalculatorAimi = mockk(relaxed = true) {
            every { getRecentGlucose() } answers {
                history.bg.filter { it.timestamp in (now - 3 * 3_600_000L)..now }.sortedByDescending { it.timestamp }.map { it.value.toFloat() }
            }
            every { getBucketedGlucoseSinceMinutes(any()) } answers {
                val back = firstArg<Int>() * 60_000L
                history.bg.filter { it.timestamp in (now - back)..now }.sortedByDescending { it.timestamp }.map { TimestampedBgSample(it.timestamp, it.value) }
            }
        }
        if (learn) harness.engine.unifiedReactivityLearner = UnifiedReactivityLearner(appContext, harness.persistenceLayer, clock, prefs, mockk(relaxed = true), storage)
        harness.engine.hypoExposureMonitor = HypoExposureMonitor(
            persistenceLayer = harness.persistenceLayer,
            dateUtil = clock,
            preferences = prefs,
            aapsLogger = mockk<AAPSLogger>(relaxed = true),
        )

        val startMs = ticks.getJSONObject(0).getLong("t")
        val basalTimes = (0 until ticks.length()).map { ticks.getJSONObject(it).getLong("t") }
        val basals = (0 until ticks.length()).map { ticks.getJSONObject(it).getJSONObject("prof").getDouble("basal") }
        val basalAt: (Long) -> Double = { t ->
            val k = basalTimes.binarySearch(t).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
            basals[k]
        }
        val bolusRows = data.getJSONArray("boluses").rows()
        // Scenario "food first": a meal bolus given at glucose below 4.5 mmol/L is given LATE_BOLUS_<min> later.
        val lateBolusMin = Regex("LATE_BOLUS_([0-9]+)").find(System.getenv("AIMI_REPLAY_PREFS").orEmpty())?.groupValues?.get(1)?.toLong() ?: 0L
        val bgTimes = history.bg.map { it.timestamp }.toLongArray()
        fun bgBefore(t: Long): Double = history.bg[(bgTimes.binarySearch(t).let { if (it >= 0) it else -it - 2 }).coerceIn(0, bgTimes.size - 1)].value
        val movedBoluses = if (System.getenv("AIMI_REPLAY_SIM") == "1" && lateBolusMin > 0)
            bolusRows.filter { !it.getBoolean(2) && it.getLong(0) >= startMs && bgBefore(it.getLong(0)) < 81.0 }
                .map { Triple(it.getLong(0), it.getLong(0) + lateBolusMin * minute, it.getDouble(1)) }
        else emptyList()
        fun movedTime(t: Long): Long = movedBoluses.firstOrNull { it.first == t }?.second ?: t
        history.boluses.replaceAll { b -> if (b.type != BS.Type.SMB && movedBoluses.any { it.first == b.timestamp }) b.copy(timestamp = movedTime(b.timestamp)) else b }
        history.boluses.sortBy { it.timestamp }
        val chain = Chain(
            startMs = startMs,
            manual = bolusRows.filter { !it.getBoolean(2) }.map { Pair(movedTime(it.getLong(0)), it.getDouble(1)) }.toMutableList(),
            realBefore = bolusRows.filter { it.getBoolean(2) && it.getLong(0) < startMs }.map { Pair(it.getLong(0), it.getDouble(1)) },
            realTempsBefore = data.getJSONArray("temps").rows().filter { it.getLong(0) < startMs }
                .map { OwnTemp(it.getLong(0), it.getDouble(1), minOf(it.getLong(0) + it.getLong(2), startMs)) },
            basalAt = basalAt,
        )
        // The database AIMI reads holds the same: human boluses, AutoISF's doses before the start, AIMI's after.
        history.boluses.removeAll { it.type == BS.Type.SMB && it.timestamp >= startMs }
        history.temps.removeAll { it.timestamp >= startMs }

        // Closed loop on a simple body model: glucose answers the insulin the algorithm gives. See [Body].
        val sim = System.getenv("AIMI_REPLAY_SIM") == "1"
        val algo = System.getenv("AIMI_REPLAY_ALGO").orEmpty().ifBlank { "aimi" }
        require(algo in setOf("aimi", "autoisf", "real")) { "unknown algorithm $algo" }
        require(sim || algo == "aimi") { "autoisf and real need the body model" }
        val prof0 = ticks.getJSONObject(0).getJSONObject("prof")
        val bodyIsf = System.getenv("AIMI_REPLAY_SIM_ISF")?.toDoubleOrNull() ?: prof0.getDouble("isf")
        val bgT = LongArray(history.bg.size) { history.bg[it].timestamp }
        val bgReal = DoubleArray(history.bg.size) { history.bg[it].value }
        fun realBgAt(t: Long): Double = bgReal[(bgT.binarySearch(t).let { if (it >= 0) it else -it - 2 }).coerceIn(0, bgT.size - 1)]
        // Hypo treatments really given (small carbs at low glucose) leave the history; the model gives its own.
        val realTreats = history.carbs.filter { it.timestamp >= startMs && it.amount <= 12.0 && realBgAt(it.timestamp) < 90.0 }
            .map { Pair(it.timestamp, it.amount) }
        val body = Body(bodyIsf, bodyIsf / prof0.getDouble("ic"), realTreats)
        movedBoluses.forEach { (from, to, u) -> body.addInsulin(from, -u); body.addInsulin(to, u) }
        // Learner "smart calculator" (SMART): a meal bolus (13 g or more carbs within 20 min) at model glucose below
        // 4.5 mmol/L waits. Checks at +10 min, +15 min, then every reading: given when glucose is at least 5.5 and
        // rising, or 1.5 mmol/L above the start and not falling; never below 4.5 or when falling; dropped after 45 min.
        // The dose is cut by the SMB given while waiting. SMART_ADJ: -20 % on a weak rise, +10 % on a sharp one.
        val smart = sim && prefsText.contains("SMART")
        // NOIOB: the bolus wizard adds negative basal IOB (insulin "owed" after a zero temp) to a meal bolus. With
        // NOIOB it does not when glucose is below 4.5 mmol/L (NOIOB55: below 5.5): the bolus is cut by that amount.
        val noIob = sim && prefsText.contains("NOIOB")
        val noIobBg = if (prefsText.contains("NOIOB55")) 99.0 else 81.0
        val iobLeft = curve(35.0, 5.0)
        fun basalIobAt(ts: Long): Double {
            var sum = 0.0
            for (tb in chain.realTempsBefore + chain.ownTemps) {
                var p0 = maxOf(tb.start, ts - 5 * 3_600_000L); val end = minOf(tb.end, ts)
                while (p0 < end) {
                    val q = minOf(p0 + 5 * minute, end)
                    sum += (tb.rate - basalAt(p0)) * (q - p0) / 3_600_000.0 * iobLeft((ts - (p0 + q) / 2) / 60_000.0).first
                    p0 = q
                }
            }
            return sum
        }
        var noIobCut = 0; var noIobUnits = 0.0
        val smartAdj = prefsText.contains("SMART_ADJ")
        class Pending(val t0: Long, val u: Double, val g0: Double, var next: Long)
        val pending = ArrayList<Pending>()
        val mealBoluses = if (smart || noIob) chain.manual.filter { b -> b.first >= startMs &&
            history.carbs.any { it.amount > 12.0 && it.timestamp - b.first in -20 * minute..20 * minute } }.toMutableList() else ArrayList()
        var smartDeferred = 0; var smartGiven = 0; var smartDropped = 0; var smartWaitMin = 0L; var smartUnitsCut = 0.0
        var lastReadingTs = startMs
        // Scenario NEED_<pct>: the body needs pct % more basal insulin (lower sensitivity). It acts like
        // insulin that is used up by the body, so glucose drifts up unless the algorithm gives more.
        // prefsText is read at the top of replayOnce
        val needPct = Regex("NEED_([0-9]+)").find(prefsText)?.groupValues?.get(1)?.toDouble() ?: 0.0
        // Scenario CARBS_<pct>: every meal (> 12 g) is pct % bigger; the parent enters it and gives the
        // meal bolus for it with the profile carb ratio, as with the real meals.
        val carbsPct = Regex("CARBS_([0-9]+)").find(prefsText)?.groupValues?.get(1)?.toDouble() ?: 0.0
        if (sim && carbsPct > 0) {
            val ic = prof0.getDouble("ic")
            history.carbs.filter { it.timestamp >= startMs && it.amount > 12.0 }.forEach { c ->
                val extra = c.amount * carbsPct / 100.0
                body.extraMeals.add(Pair(c.timestamp, extra))
                body.addInsulin(c.timestamp, extra / ic)
                chain.extraManual.add(Pair(c.timestamp, extra / ic))
                history.boluses.add(BS(timestamp = c.timestamp, amount = extra / ic, type = BS.Type.NORMAL, iCfg = ICfg(insulinLabel = "replay", peak = 45, dia = 5.0, concentration = 1.0)))
            }
            history.boluses.sortBy { it.timestamp }
            history.carbs.replaceAll { c -> if (c.timestamp >= startMs && c.amount > 12.0) c.copy(amount = c.amount * (1 + carbsPct / 100.0)) else c }
            println("AIMI replay: ${body.extraMeals.size} meals made bigger")
        }
        val cobScale = 1.0 + carbsPct / 100.0
        if (movedBoluses.isNotEmpty()) println("AIMI replay: ${movedBoluses.size} meal boluses moved later")
        if (sim) history.carbs.removeAll { c -> realTreats.any { it.first == c.timestamp } }
        val realSmbAfter = bolusRows.filter { it.getBoolean(2) && it.getLong(0) >= startMs }.map { Pair(it.getLong(0), it.getDouble(1)) }
        val realTemps = data.getJSONArray("temps").rows().map { Triple(it.getLong(0), it.getDouble(1), it.getLong(2)) }.sortedBy { it.first }
        fun realRateAt(p: Long): Double? = realTemps.lastOrNull { it.first <= p && p < it.first + it.third }?.second
        var bgIdx = bgT.indexOfFirst { it > startMs }.let { if (it < 0) bgT.size else it }
        var smbState = ticks.getJSONObject(0).optBoolean("smbOk", true)
        // Phone automations. Hypo protection: below 4.2 mmol/L SMB off for 90 min (a temp target that ends by
        // itself). "Защита 2": SMB back on above Z2_<mg/dL> (default 117 = 6.5) when rising.
        val z2On = Regex("Z2_([0-9]+)").find(prefsText)?.groupValues?.get(1)?.toDouble() ?: 117.0
        var smbOffAt = Long.MIN_VALUE / 2
        // Learner "rebound guard": after a hypo treatment, SMB is held for GUARD_<min> unless food shows up
        // (a meal over 12 g logged, or glucose over 9 mmol/L and rising fast). It can only hold insulin.
        val guardMin = Regex("GUARD_([0-9]+)").find(prefsText)?.groupValues?.get(1)?.toLong() ?: 0L
        var guardTicks = 0
        var prevNow = startMs
        var traceLeft = if (System.getenv("AIMI_REPLAY_TRACE") == "1") 25 else 0
        val autoIsf = DetermineBasalAutoISF(mockk(relaxed = true))

        val out = JSONArray()
        var failed = 0
        var lastGuardRefresh = 0L
        var guardHold = false
        for (i in 0 until ticks.length()) {
            val tick = ticks.getJSONObject(i)
            now = tick.getLong("t")
            if (cobScale != 1.0) {
                tick.put("cob", tick.getDouble("cob") * cobScale)
                tick.put("carbs3h", tick.getDouble("carbs3h") * cobScale)
            }
            tdd24 = tick.optDouble("tdd24", meta.getDouble("tdd"))
            tdd7 = tick.optDouble("tdd7", meta.getDouble("tdd"))
            below24 = tick.optDouble("below24", 0.0)
            var gsSim: GlucoseStatusAIMI? = null
            if (sim) {
                // Insulin between the last tick and this one: what the algorithm set, against what really ran.
                var p = prevNow
                while (p < now) {
                    val q = minOf(p + 5 * minute, now)
                    val b = basalAt(p)
                    val real = realRateAt(p) ?: b
                    val mine = if (algo == "real") real else chain.activeTemp(p)?.rate ?: b
                    val net = (mine - real) * (q - p) / 3_600_000.0
                    if (net != 0.0) body.addInsulin((p + q) / 2, net)
                    if (needPct > 0) body.addNeed((p + q) / 2, b * needPct / 100.0 * (q - p) / 3_600_000.0)
                    p = q
                }
                if (algo != "real") realSmbAfter.filter { it.first in prevNow until now }.forEach { body.addInsulin(it.first, -it.second) }
                // Glucose up to now, from the model; the family treats a low as they do.
                while (bgIdx < bgT.size && bgT[bgIdx] <= now) {
                    val ts = bgT[bgIdx]
                    val v = body.bgAt(ts, bgReal[bgIdx])
                    history.bg[bgIdx].value = v
                    if (v < 70.0 && (body.treats.lastOrNull()?.let { ts - it.first >= 20 * minute } != false)) {
                        body.treats.add(Pair(ts, 6.0))
                        history.carbs.add(CA(timestamp = ts, duration = 0L, amount = 6.0))
                    }
                    if (smart || noIob) {
                        // A meal bolus whose time has come: wait if glucose is low.
                        val due = mealBoluses.filter { it.first in (lastReadingTs + 1)..ts }
                        for (b0 in due) {
                            mealBoluses.remove(b0)
                            var b = b0
                            if (noIob && v < noIobBg) {
                                val cut = minOf(b.second, -minOf(0.0, basalIobAt(ts)))
                                if (cut > 0.0) {
                                    chain.manual.remove(b); b = Pair(b.first, b.second - cut); chain.manual.add(b)
                                    body.addInsulin(b.first, -cut)
                                    history.boluses.replaceAll { x -> if (x.type != BS.Type.SMB && x.timestamp == b.first) x.copy(amount = b.second) else x }
                                    noIobCut++; noIobUnits += cut
                                }
                            }
                            if (!smart || v >= 81.0) continue
                            chain.manual.remove(b); body.addInsulin(b.first, -b.second)
                            history.boluses.removeAll { it.type != BS.Type.SMB && it.timestamp == b.first }
                            pending.add(Pending(b.first, b.second, v, b.first + 10 * minute)); smartDeferred++
                        }
                        val it5 = (bgT.binarySearch(ts - 5 * minute).let { k -> if (k >= 0) k else -k - 2 }).coerceAtLeast(0)
                        val d5 = v - history.bg[it5].value
                        val done = ArrayList<Pending>()
                        for (pd in pending) {
                            if (ts < pd.next) continue
                            val fireAt = if (prefsText.contains("SMART6")) 108.0 else 99.0
                            val safe = v >= 81.0 && d5 >= 0.0 && ((v >= fireAt && d5 > 0.0) || v >= pd.g0 + 27.0)
                            if (safe) {
                                val lowCut = if (prefsText.contains("SMART_LOW20")) 0.8 else 1.0
                                val factor = lowCut * (if (!smartAdj) 1.0 else if (d5 < 2.0) 0.8 else if (d5 > 6.0) 1.1 else 1.0)
                                val smbSince = chain.ownSmb.filter { it.first in pd.t0..ts }.sumOf { it.second }
                                val dose = (pd.u * factor - smbSince).coerceAtLeast(0.0)
                                smartUnitsCut += pd.u - dose
                                if (dose > 0.0) {
                                    chain.manual.add(Pair(ts, dose)); body.addInsulin(ts, dose)
                                    history.boluses.add(BS(timestamp = ts, amount = dose, type = BS.Type.NORMAL, iCfg = ICfg(insulinLabel = "replay", peak = 45, dia = 5.0, concentration = 1.0)))
                                }
                                smartGiven++; smartWaitMin += (ts - pd.t0) / minute; done.add(pd)
                            } else if (ts - pd.t0 >= 45 * minute) {
                                smartDropped++; smartUnitsCut += pd.u; done.add(pd)
                            } else {
                                pd.next = if (pd.next == pd.t0 + 10 * minute) pd.t0 + 15 * minute else ts + minute
                            }
                        }
                        pending.removeAll(done)
                    }
                    lastReadingTs = ts
                    bgIdx++
                }
                gsSim = glucoseStatus(history.bg, bgT, now)
                // The automations of the phone: SMB off below 4.2 mmol/L, back on above 6.5 when rising.
                gsSim?.let { gs ->
                    if (gs.glucose < 75.6) { smbState = false; smbOffAt = now }
                    else if (gs.glucose > z2On && gs.shortAvgDelta > 1.8) smbState = true
                    else if (!smbState && now - smbOffAt >= 90 * minute) smbState = true
                }
                guardHold = false
                if (guardMin > 0) {
                    val lt = body.treats.lastOrNull()?.first
                    val gs = gsSim
                    if (lt != null && gs != null && now - lt < guardMin * minute) {
                        val meal = history.carbs.any { it.amount > 12.0 && it.timestamp in (lt - 30 * minute)..now }
                        val strongRise = gs.glucose > 162.0 && gs.shortAvgDelta > 3.6
                        if (!meal && !strongRise) { guardHold = true; if (smbState) guardTicks++ }
                    }
                }
                val d24 = body.insulinBetween(now - 86_400_000L, now)
                val d7 = body.insulinBetween(now - 7 * 86_400_000L, now) / 7.0
                tdd24 += d24
                tdd7 += d7
                val day = history.bg.subList(bgT.binarySearch(now - 86_400_000L).let { if (it >= 0) it else -it - 1 }.coerceAtMost(bgIdx), bgIdx)
                below24 = if (day.isEmpty()) 0.0 else 100.0 * day.count { it.value < 70.0 } / day.size
            }
            prevNow = now
            if (now - lastGuardRefresh > 60 * minute) {
                runBlocking { harness.engine.refreshHypoExposure() }
                lastGuardRefresh = now
            }
            val row = JSONObject().put("t", now)
            try {
                val chained = chainedInputs(chain, tick, now)
                val smbOk = if (sim) smbState && !guardHold else tick.optBoolean("smbOk", true)
                val rt = when (algo) {
                    "aimi" -> runTick(harness, tick, meta, now, chained, gsSim, smbOk)
                    "autoisf" -> runTickAutoIsf(
                        autoIsf, tick, meta, now, chained, gsSim!!, smbOk,
                        liveVs = if (aisfLive) autoIsf321Sens(history.bg, bgT, now, tick) else null,
                    )
                    else -> realTick(realSmbAfter, prevNowOf(ticks, i), now, realRateAt(now), basalAt(now))
                }
                if (sim && algo != "real") (rt.units ?: 0.0).takeIf { it > 0.0 }?.let { body.addInsulin(now, it) }
                if (sim) row.put("bg", gsSim?.glucose ?: JSONObject.NULL).put("smbOk", smbOk).put("guard", guardHold).put("ntreat", body.treats.size)
                val smb = rt.units ?: 0.0
                if (smb > 0.0) {
                    chain.ownSmb.add(Pair(now, smb))
                    history.boluses.add(BS(timestamp = now, amount = smb, type = BS.Type.SMB, iCfg = ICfg(insulinLabel = "replay", peak = 45, dia = 5.0, concentration = 1.0)))
                }
                // TEMPCAP (test only): while the rebound guard holds, a temp basal above the profile basal is cut to it.
                val profBasal = tick.getJSONObject("prof").getDouble("basal")
                val rate = if (guardHold && prefsText.contains("TEMPCAP") && (rt.rate ?: 0.0) > profBasal) profBasal else rt.rate
                val dur = rt.duration
                if (rate != null && dur != null) {
                    chain.activeTemp(now)?.let { it.end = now }
                    if (dur > 0) {
                        chain.ownTemps.add(OwnTemp(now, rate, now + dur * minute))
                        history.temps.add(TB(timestamp = now, type = TB.Type.NORMAL, isAbsolute = true, rate = rate, duration = dur * minute))
                    }
                }
                if (learn && i % 12 == 0) {
                    row.put("learn", JSONObject()
                        .put("basal", harness.engine.basalLearner.getMultiplier())
                        .put("react", harness.engine.unifiedReactivityLearner.getCombinedFactor(Instant.ofEpochMilli(now).atZone(ZoneOffset.ofHours(3)).hour)))
                }
                row.put("iob", chained.iobArray[0].iob)
                    .put("errors", (rt.consoleError ?: emptyList<String>()).joinToString(" | ").take(400))                    .put("pkpd", (rt.consoleLog ?: emptyList<String>()).filter { it.contains("PKPD") || it.contains("DIA (learned)") || it.contains("ISF") || it.contains("asal") }.joinToString(" | ").take(900))
                // Full AIMI log for some ticks with a high temp at a normal glucose: to see which part set it.
                val basalNow = tick.getJSONObject("prof").getDouble("basal")
                if (traceLeft > 0 && algo == "aimi" && (rt.rate ?: 0.0) > basalNow * 1.5 && (gsSim?.glucose ?: 999.0) < 125.0 && i % 7 == 0) {
                    traceLeft--
                    row.put("trace", (rt.consoleLog ?: emptyList<String>()).joinToString("\n").take(20_000))
                }
                row.put("rate", rt.rate ?: JSONObject.NULL)
                    .put("dur", rt.duration ?: JSONObject.NULL)
                    .put("units", rt.units ?: 0.0)
                    .put("req", rt.insulinReq ?: JSONObject.NULL)
                    .put("ev", rt.eventualBG ?: JSONObject.NULL)
                    .put("reason", rt.reason.toString().take(600))
            } catch (e: Throwable) {
                failed++
                row.put("error", e.javaClass.simpleName)
            }
            out.put(row)
            if (i % 200 == 199) {
                // mockk keeps every call it saw; over thousands of ticks that fills the heap. The answers stay.
                clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
                // What is done so far is kept even if a later tick stops the run.
                write(outPath, out)
            }
        }
        write(outPath, out)
        AimiReplayClock.override = null
        // Counts only: no values of the input reach the test log.
        if (sim) println("AIMI replay: body model, algorithm $algo, ${body.treats.size} model hypo treatments, guard held SMB on $guardTicks ticks")
        if (noIob) println("AIMI replay: NOIOB cut $noIobCut meal boluses by ${"%.2f".format(noIobUnits)} U in total")
        if (smart) println("AIMI replay: smart calculator deferred $smartDeferred meal boluses, given $smartGiven (mean wait ${if (smartGiven > 0) smartWaitMin / smartGiven else 0} min), dropped $smartDropped, units cut ${"%.2f".format(smartUnitsCut)}")
        println("AIMI replay: ${ticks.length()} ticks, $failed failed")
    }

    private fun write(path: String, out: JSONArray) =
        GZIPOutputStream(File(path).outputStream()).bufferedWriter().use { it.write(out.toString()) }

    private class History(val bg: MutableList<GV>, val boluses: MutableList<BS>, val carbs: MutableList<CA>, val temps: MutableList<TB>)

    /** A temp basal AIMI set in the replay; [end] moves earlier when the next one replaces it. */
    private class OwnTemp(val start: Long, val rate: Double, var end: Long)

    /**
     * The insulin of the replay: the human boluses as they were, and from [startMs] on AIMI's own SMBs
     * and temp basals instead of AutoISF's. Before [startMs] everything is as it really was, so the
     * first ticks start from the real insulin on board.
     */
    private inner class Chain(
        val startMs: Long,
        val manual: MutableList<Pair<Long, Double>>,
        val realBefore: List<Pair<Long, Double>>,
        val realTempsBefore: List<OwnTemp>,
        val basalAt: (Long) -> Double,
    ) {
        val ownSmb = mutableListOf<Pair<Long, Double>>()
        /** Extra meal boluses of the CARBS scenario. */
        val extraManual = mutableListOf<Pair<Long, Double>>()
        val ownTemps = mutableListOf<OwnTemp>()

        fun activeTemp(now: Long): OwnTemp? = ownTemps.lastOrNull { it.start <= now && now < it.end }

        /** Every dose that can act at [now], temp basals as net insulin in 5-minute pieces up to [until]. */
        fun doses(now: Long, diaMs: Long, until: Long): List<Pair<Long, Double>> {
            val from = now - diaMs
            val out = ArrayList<Pair<Long, Double>>()
            manual.filterTo(out) { it.first in from..now }
            extraManual.filterTo(out) { it.first in from..now }
            realBefore.filterTo(out) { it.first in from..now }
            ownSmb.filterTo(out) { it.first in from..now }
            for (tb in realTempsBefore + ownTemps) {
                val end = minOf(tb.end, until)
                var p = maxOf(tb.start, from)
                while (p < end) {
                    val q = minOf(p + 5 * minute, end)
                    val net = (tb.rate - basalAt(p)) * (q - p) / 3_600_000.0
                    if (net != 0.0) out.add(Pair((p + q) / 2, net))
                    p = q
                }
            }
            return out
        }
    }

    /** oref exponential insulin curve: (insulin on board, activity per minute) for one unit after [m] minutes. */
    private fun curve(peak: Double, diaHours: Double): (Double) -> Pair<Double, Double> {
        val td = diaHours * 60.0
        val tau = peak * (1 - peak / td) / (1 - 2 * peak / td)
        val a = 2 * tau / td
        val sFactor = 1 / (1 - a + (1 + a) * Math.exp(-td / tau))
        return { m ->
            when {
                m < 0 -> Pair(0.0, 0.0)
                m >= td -> Pair(0.0, 0.0)
                else -> Pair(
                    1 - sFactor * (1 - a) * ((m * m / (tau * td * (1 - a)) - m / tau - 1) * Math.exp(-m / tau) + 1),
                    (sFactor / (tau * tau)) * m * (1 - m / td) * Math.exp(-m / tau)
                )
            }
        }
    }

    /**
     * Virtual Eva 2.0 (prefs SYNTH_<days>): a made-up but Eva-like life in closed loop with the real AutoISF.
     *
     * Body, per minute: glucose change = liver output (true basal need x true ISF) - insulin acting x true ISF x day factor
     * + carbs absorbed x true CSF + the liver's answer to a low (KCR) + slow noise (NOISE). The phone profile (what AAPS
     * believes) and the true body values come from `synth` in the encrypted input, never from this file.
     * Sensor: 5 min lag, noise, reads low at the bottom, rare one-minute spikes.
     * Family: meals on Eva's daily pattern with a bolus from the wizard (it adds negative basal IOB back, as the real
     * wizard does; NOIOB stops that at low glucose), 6 g for a low (sensor below 3.9, again after 20 min), and sometimes
     * a manual correction on a rebound (CORR_<percent>, default 30). Phone automations and the learner switches
     * (Z2_, GUARD_, TEMPCAP, NOIOB) work as in the replay. Other tokens: SEED_<n>, KCR_<x>, NOISE_<x>, DAYSD_<x>.
     */
    private fun synthetic(data: JSONObject, outPath: String, prefsText: String) {
        fun tok(name: String, def: Double) = Regex("${name}_([0-9.]+)").find(prefsText)?.groupValues?.get(1)?.toDouble() ?: def
        val cfg = data.getJSONObject("synth")
        // The phone's max basal (the replay input assumes 4.0; Eva's phone has its own value in synth).
        val meta = JSONObject(data.getJSONObject("meta").toString()).put("maxBasal", cfg.optDouble("maxBasal", data.getJSONObject("meta").getDouble("maxBasal")))
        // SMBMIN_<m> / UAMMIN_<m>: AutoISF maxSMBBasalMinutes / maxUAMSMBBasalMinutes (Eva's phone: 40 / 40).
        Regex("SMBMIN_([0-9]+)").find(prefsText)?.let { meta.put("maxSmbMin", it.groupValues[1].toInt()) }
        Regex("UAMMIN_([0-9]+)").find(prefsText)?.let { meta.put("maxUamSmbMin", it.groupValues[1].toInt()) }
        // WACC_/WBRK_/WLOW_/WHIGH_/WPP_/WDUR_/WMIN_/WMAX_<x>: AutoISF weights (accel, brake, lower range, higher range,
        // pp, dura, min, max) of the model loop.
        aw = AisfWeights(
            acce = tok("WACC", 0.1), brake = tok("WBRK", 0.20), lower = tok("WLOW", 0.15), higher = tok("WHIGH", 0.1),
            pp = tok("WPP", 0.01), dura = tok("WDUR", 0.5), min = tok("WMIN", 0.3), max = tok("WMAX", 1.2)
        )
        val days = tok("SYNTH", 28.0).toInt()
        val stressTokens = parseSyntheticStressTokens(prefsText, days)
        val rnd = Random(tok("SEED", 1.0).toLong())
        val kcr = tok("KCR", 0.03)
        val noiseSd = tok("NOISE", 0.25)
        val daySd = tok("DAYSD", 0.12)
        // NOISEPHI_<x>: how slowly the glucose noise changes (0.98 = minutes, 0.995 = hours); SBIAS_<x>: low-end sensor bias.
        val noisePhi = tok("NOISEPHI", 0.98)
        val sBias = tok("SBIAS", 0.3)
        val corrPct = tok("CORR", 30.0)
        val z2On = tok("Z2", 117.0)
        val guardMin = tok("GUARD", 0.0).toLong()
        val tempCap = prefsText.contains("TEMPCAP")
        val noIob = prefsText.contains("NOIOB")
        // UKF: the loop sees the AAPS Kalman (UKF) smoothed glucose on 5-minute data, as on Eva's phone.
        // The family (alarms, wizard) still sees the raw sensor value.
        val ukf = if (prefsText.contains("UKF")) UnscentedKalmanFilterPlugin(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)) else null
        val noIobBg = if (prefsText.contains("NOIOB55")) 99.0 else 81.0
        // Learner (LEARNG): learns the guard window (from 0 = no guard) and the temp basal cap on a rebound (from 2x profile)
        // from the outcome of each rebound. A new low after SMB or a high temp -> stricter (window +20 min, cap -0.2x);
        // three overshoots over 10 mmol/L in a row without a low -> a little looser (window -10 min, cap +0.05x).
        val learnG = prefsText.contains("LEARNG")
        // LEARNG2: the learner asks "what if": a low counts against the loop only if, without the extra insulin the loop
        // gave in the rebound window (SMB, temp basal above profile), the lowest value would have stayed at 75 or more;
        // an overshoot counts against the guard only if the insulin it held back would have kept the peak under 180.
        val learnG3 = prefsText.contains("LEARNG3")
        val learnG2 = prefsText.contains("LEARNG2") || learnG3
        // LEARNG3: the guard lets SMB go before the window ends when insulin is really needed: glucose went higher than the
        // treatment explains (glucose at the treatment + expected rebound + margin) and still rises, or it stays flat over 10
        // mmol/L for 15 min after the peak. Expected rebound is learned from rebounds without food; the margin grows after a
        // release that the what-if check blames for a low, and shrinks a little after an overshoot the guard caused.
        var expRise = 50.0; var relMargin = 30.0; var treatBg = 0.0; var releases = 0
        var lowsByLoop = 0; var lowsAnyway = 0; var overAvoidable = 0; var loosenScore = 0
        var guardW = if (learnG) 0.0 else guardMin.toDouble()
        // CAPX_<x>: a fixed temp basal cap on a rebound, x times the profile basal (with TEMPCAP), e.g. what a learner chose.
        // RGAPP: the APP's rebound guard exactly (branch learner-rebound, ReboundGuardEngine): 120 min after the last hypo
        // treatment no SMB and the temp basal at most 1.5x the profile basal; lets go on a logged meal (from 30 min before
        // the first treatment of the window) or at a loop (smoothed) glucose of 250 or more. Fixed, no learning.
        val rgApp = prefsText.contains("RGAPP")
        // RGAPP2: RGAPP plus the early releases of LEARNG3 with FIXED numbers (no learning): a strong rise (over 162 and
        // short delta over 3.6), a rise the treatment does not explain (80 mg/dL over the glucose at the treatment and
        // still rising, short delta over 1), or a flat high (over 180, short delta -1..1) later than 45 min.
        val rgApp2 = prefsText.contains("RGAPP2")
        // RGWIN_<min> / RGCAP_<x>: other window and temp basal cap for RGAPP (default 120 min, 1.5x), e.g. what LEARNG3 learns.
        val rgWin = tok("RGWIN", 120.0).toLong()
        // RGNOMEAL: a logged meal does NOT let RGAPP go (SMB stay off, temp cap stays; the meal bolus is given as usual).
        val rgNoMeal = prefsText.contains("RGNOMEAL")
        var capMult = if (learnG) 2.0 else if (rgApp) tok("RGCAP", 1.5) else tok("CAPX", 1.0)
        val capOn = tempCap || learnG || rgApp
        var overStreak = 0; var tighten = 0; var loosen = 0
        // Eva changes (CHG_<day>): from that day insulin acts CHGISF_<x> as strongly, the liver answers a low CHGKCR_<x> times.
        val chgDay = tok("CHG", 9999.0).toInt()
        val chgIsf = tok("CHGISF", 1.0); val chgKcr = tok("CHGKCR", 1.0)
        // PROF_<name>: run with another phone profile kept in synth.profiles.<name> of the encrypted input (basal, isf, ic).
        val profName = Regex("PROF_([A-Za-z0-9]+)").find(prefsText)?.groupValues?.get(1)
        val prof = profName?.let { cfg.getJSONObject("profiles").getJSONObject(it) }
        // PROFX_<x>: the phone profile basal starts x times off (stress test: far start).
        val profX = tok("PROFX", 1.0)
        val profBasal = DoubleArray(24) { Math.round((prof ?: cfg).getJSONArray(if (prof != null) "basal" else "profBasal").getDouble(it) * profX * 100) / 100.0 }
        // NEEDDX_<x>: the true basal need of the day hours (10-21 h) times x (the encrypted values are night-based).
        val needDx = tok("NEEDDX", 1.0)
        val needBasal = (0 until 24).map { cfg.getJSONArray("needBasal").getDouble(it) * (if (it in 10..21) needDx else 1.0) }
        var isfP = prof?.getDouble("isf") ?: cfg.getDouble("profIsf"); val icP = prof?.getDouble("ic") ?: cfg.getDouble("profIc")
        // LEARNCR_<k>: the meal CR follows the basal learner. When the learner has moved the whole basal by r (sum now /
        // sum at start), the CR becomes icP / (1 + k * (r - 1)), kept within 0.75-1.25 of icP; both ways.
        val basalStart = profBasal.sum(); var icNow = icP; val learnCr = tok("LEARNCR", 0.0)
        val targetP = prof?.optDouble("target", cfg.getDouble("profTarget")) ?: cfg.getDouble("profTarget")
        // NIGHTT_<mg/dL>: the LOOP's target from 21:00 to 06:00 (the wizard keeps the profile target), e.g. a night
        // temporary target.
        val nightT = tok("NIGHTT", 0.0)
        // HEXP (Claude, test only): the learner idea from AIMI's hypo exposure guard (Boost V5). Once a day: the readings of
        // the last 14 days (at least 7 days and 1500 readings); under 3.9 over 4 % or under 3.0 over 1 % -> SMB and the part
        // of a temp basal above the profile basal x0.92; over 6 % / 1.5 % -> x0.85. It never touches less insulin.
        val hExp = prefsText.contains("HEXP"); var hExpScale = 1.0; var hExpDay = -1; var hExpCutU = 0.0; var hExpDays = 0
        // NIGHTSMB_<pct> (Claude, test only): from 22:00 to 06:00 with no meal of 13 g or more in the last 4 h, the SMB is
        // pct % of what the loop asks (0 = no SMB). The idea from AIMI's "Red Carpet" fix (no full SMB on a guessed meal).
        val nightSmbPct = tok("NIGHTSMB", -1.0); var nightSmbCutU = 0.0; var nightSmbTicks = 0
        val isfT = cfg.getDouble("isfTrue"); val csfT = isfT / tok("CRT", cfg.getDouble("crTrue"))
        val peak = cfg.getDouble("peak"); val dia = cfg.getDouble("dia")
        val t0 = cfg.getLong("t0")
        val tz = ZoneOffset.ofHours(3)
        fun hourOf(t: Long) = Instant.ofEpochMilli(t).atZone(tz).hour
        // OUTDAY is a one-based whole-day multiplier. GAP removes all sensor samples for the selected duration.
        // The blackout is day 4 at 02:00 in the synthetic UTC+3 clock; the following hour is marked as recovery.
        val gapStart = stressTokens.gapMinutes?.let {
            Instant.ofEpochMilli(t0).atZone(tz).toLocalDate().plusDays(3).atTime(2, 0).atZone(tz).toInstant().toEpochMilli()
        }
        val gapEnd = gapStart?.plus((stressTokens.gapMinutes ?: 0) * minute)
        fun isSensorGapActive(at: Long): Boolean {
            val start = gapStart ?: return false
            val finish = gapEnd ?: return false
            return at >= start && at < finish
        }
        fun isSensorGapAffected(at: Long): Boolean {
            val start = gapStart ?: return false
            val finish = gapEnd ?: return false
            return at >= start && at < finish + 60 * minute
        }
        val iobCurve = curve(peak, dia)
        // Share of a dose still to act after m minutes: all of it before the dose acts.
        fun iobLeft(m: Double): Pair<Double, Double> = if (m <= 0.0) Pair(1.0, 0.0) else iobCurve(m)

        // Meals of every day: slot (hour, minute sd, probability, grams, grams sd).
        class Meal(val t: Long, val logged: Double, val eaten: Double, val a: Double, val b: Double)
        val meals = ArrayList<Meal>()
        val slots = cfg.getJSONArray("meals")
        for (d in 0 until days) for (k in 0 until slots.length()) {
            val sl = slots.getJSONArray(k)
            if (rnd.nextDouble() > sl.getDouble(2)) continue
            val tm = t0 + d * 86_400_000L + (sl.getDouble(0) * 60 + rnd.nextGaussian() * sl.getDouble(1)).toLong().coerceAtLeast(0) * minute
            val g = ((sl.getDouble(3) + rnd.nextGaussian() * sl.getDouble(4)) * tok("MEALX", 1.0)).coerceIn(5.0, 80.0).roundToInt().toDouble()
            val eaten = if (rnd.nextDouble() < 0.15) g * (0.6 + 0.2 * rnd.nextDouble()) else g
            val fast = rnd.nextDouble() < 0.25
            meals.add(Meal(tm, g, eaten, if (fast) 60.0 else 150.0, if (fast) 150.0 else 270.0))
        }
        meals.sortBy { it.t }
        val dayFactor = DoubleArray(days + 1) { Math.exp(rnd.nextGaussian() * daySd) }

        fun triCdf(m: Double, a: Double, b: Double) = when {
            m <= 0 -> 0.0
            m <= a -> m * m / (a * b)
            m < b -> 1.0 - (b - m) * (b - m) / ((b - a) * b)
            else -> 1.0
        }
        // Body state.
        val doses = ArrayList<Pair<Long, Double>>()          // insulin really given (basal minutes, SMB, boluses)
        var donePtr = 0
        val eatenList = ArrayList<Meal>()                    // carbs really eaten (meals and treatments)
        var g = 110.0
        var z = 0.0; var e = 0.0; var sens = g
        // AAPS side.
        val chain = Chain(startMs = t0, manual = ArrayList(), realBefore = emptyList(), realTempsBefore = emptyList(),
            basalAt = { t -> profBasal[hourOf(t)] })
        class Logged(val t: Long, val g: Double, var left: Double) {
            var absorbedByCob = 0.0
            var absorbedByMinRate = 0.0
            var absorbedAt: Long? = null
        }
        val logged = ArrayList<Logged>()
        // Keep meal-level absorption provenance for the report-only Stage-0 COB filter.
        val allLogged = ArrayList<Logged>()
        val readT = ArrayList<Long>(); val readV = ArrayList<Double>()
        val autoIsf = DetermineBasalAutoISF(mockk(relaxed = true))
        val weightProbeEngine by lazy { DetermineBasalAutoISF(mockk(relaxed = true)) }
        var smbState = true; var smbOffAt = Long.MIN_VALUE / 2
        var lastTreat = Long.MIN_VALUE / 2; var nTreat = 0; var nCorr = 0; var nMeals = 0; var corrAsked = false
        val lateB = tok("LATEB", 0.0); var nLateB = 0
        val lateOn = prefsText.contains("LATE"); val lateCob = prefsText.contains("LATECOB"); val latePct = tok("LATEPCT", 50.0) / 100.0
        val mealLog = ArrayList<Pair<Long, Double>>(); val lateDone = HashSet<Long>(); var nLate = 0; var lateU = 0.0
        val canEvery = tok("CANCH", 0.0)
        val stDrift = tok("DRIFT", 0.0); val stIll = tok("ILL", -1.0).toInt(); val stDawn = tok("DAWN", 1.0)
        // DAYNEED_<x>: the body's basal need 10-18 h times x (a day basal the profile has wrong; the meals are there too).
        val stDay = tok("DAYNEED", 1.0)
        val stAct = tok("ACT", -1.0).toInt(); val stFail = tok("CANFAIL", 0.0).toInt(); val stComp = tok("COMPRESS", 0.0)
        val stUnlog = tok("UNLOG", 0.0); val compRnd = Random(tok("SEED", 1.0).toLong() + 11); val unRnd = Random(tok("SEED", 1.0).toLong() + 13)
        var compUntil = 0L; var nUnlog = 0
        val treatFix = tok("TREAT", 6.0); val treatL = prefsText.contains("TREATL"); var treatSum = 0.0
        val smartS = prefsText.contains("SMARTS")
        class Pending(val t: Long, val g: Double, val bg: Double)
        val splitP = tok("SPLIT", 100.0) / 100.0
        val splitMin = tok("SPLITMIN", 45.0).toLong()
        class Split(val t: Long, val u: Double, val smb0: Double, val maxMin: Long)
        val splitType = prefsText.contains("SPLITTYPE")
        val markRnd = Random(tok("SEED", 1.0).toLong() + 7)
        // SPLITABS: the rest waits for SEEN absorption - the AAPS deviation (rise beyond what insulin explains) above
        // 6 mg/dL per 5 min in two loop cycles in a row - instead of a glucose level.
        val splitAbs = prefsText.contains("SPLITABS")
        var lastDev = 0.0; var devStreak = 0
        val splits = ArrayList<Split>(); var nSplit = 0; var nSplitGiven = 0; var nSplitDrop = 0
        // SPLITAPP: the APP's split meal bolus exactly (branch learner-split, SplitBolusEngine): a meal of 13 g or more
        // marked fast (right 85 % of the time) gets the whole dose now, any other 60 % of the whole calculator dose now
        // (SPLITAPPSLOW: 50 %, dropped after 180 min). The rest is checked every loop run from 20 min: covered when the SMB
        // since the meal reach it; dropped after 90 min; waits under 4.5 or while the smoothed glucose fell over 15 min;
        // given at 5.5 or more with a 15 min rise of 9 mg/dL or more, or a deviation of 2 or more.
        val splitApp = prefsText.contains("SPLITAPP"); val splitAppSlow = prefsText.contains("SPLITAPPSLOW")
        val appSplits = ArrayList<Split>(); var nSplitCovered = 0; var nRgHold = 0
        var nRgSmbEligible = 0; var nRgCapApplied = 0
        var nRgMealRelease = 0; var nRgHighRelease = 0; var nRgRiseRelease = 0
        // SPLITRISK_<pct>: with SPLITAPP, a RISKY meal (within 3 h after a hypo treatment, or glucose falling 0.3 mmol/L
        // or more over the last 15 min) gets only <pct> % now, also when marked fast; the rest as any split rest.
        val splitRisk = if (Regex("SPLITRISK_([0-9.]+)").containsMatchIn(prefsText)) tok("SPLITRISK", 60.0) / 100.0 else -1.0
        // MEALAUDIT (report-only): for every meal of 13 g or more, was it within 3 h after a hypo treatment, was the glucose
        // falling, and was there a reading under 70 within 4 h after it.
        val mealAudit = prefsText.contains("MEALAUDIT")
        class MealMark(val t: Long, val afterHypo: Boolean, val falling: Boolean)
        val mealMarks = ArrayList<MealMark>()
        var pend: Pending? = null; var nDelayed = 0; var nFired = 0; var nCancel = 0; var delaySum = 0L
        // CHAIN_<pct>: a meal within 3 h after a hypo treatment gets only <pct> % of its meal part now (default 50); the rest
        // waits as a split part (seen rise, from SPLITMIN, dropped after 120 min). Breaks "low -> meal bolus -> low".
        val chainP = tok("CHAIN", 0.0) / 100.0; var nChain = 0
        // LEARNCRM: the meal CR learns per meal block (05-11, 11-17, 17-05) from the last 7 days, like LEARNCR2 per block
        // (>= 4 meals in the block, lows >= 25 % -> 7 % weaker, highs >= 40 % with lows <= 10 % -> 7 % stronger, 0.75-1.25).
        val learnCrm = prefsText.contains("LEARNCRM"); val learnCrm2 = prefsText.contains("LEARNCRM2"); val crBlock = doubleArrayOf(1.0, 1.0, 1.0)
        fun blockOf(hh: Int) = if (hh in 5..10) 0 else if (hh in 11..16) 1 else 2
        fun icAt(tm: Long) = icNow * crBlock[blockOf(hourOf(tm))]
        // SMARTL: the smart calculator's "food first" level learns (start 4.5 mmol/L, 4.5-6.5): a meal bolus given at once
        // that is followed by a low within 150 min, when glucose at the bolus was under level + 1.5, raises the level by
        // 0.25; a delayed meal that went over 10 within 3 h without a low lowers it by 0.1. Falling glucose (more than
        // 0.5 mmol/L in 15 min) within level + 1 also waits.
        val smartL = prefsText.contains("SMARTL"); var smartThr = 81.0; var smartUp = 0; var smartDown = 0
        class MealWatch(val t: Long, val bg: Double, val delayed: Boolean) { var min = 999.0; var max = 0.0 }
        val mealWatch = ArrayList<MealWatch>()
        // GUARDCHAIN: two or more hypo treatments in 4 h = a swing; the rebound guard window is 1.5x longer then (max 240).
        val guardChain = prefsText.contains("GUARDCHAIN"); val treatTimes = ArrayList<Long>(); var nGuardChain = 0
        // PCTCARD: the learner's profile percentage card, daily at 06:00, at least 2 days after its last change. Last 3 days:
        // highs (>10) over 8 % with lows (<3.9) at most 3 % and (TDD 15 % over the 14 days before, or highs over 12 %) ->
        // +10 % (max 130 %); lows over 4 % -> -10 % (min 80 %). A percentage scales basal up and ISF and CR down, as in AAPS.
        val pctCard = prefsText.contains("PCTCARD"); var pctNow = 1.0; var lastPctDay = -99; var pctUp = 0; var pctDown = 0
        // PCTHYS: the percentage goes down only after lows over 4 % at two checks in a row (or over 6 % at once); one bad
        // day does not undo it. Stops the up-down swing seen with PCTCARD alone.
        val pctHys = prefsText.contains("PCTHYS"); var pctLowStreak = 0
        // PCTSTRICT: up only with lows at most 2 % and hypo treatment grams of the last 3 days not above the 14 days
        // before (the up step must not buy fewer highs with more hypo carbs); PCTSTEP_<pct> step size (default 10).
        val pctStrict = prefsText.contains("PCTSTRICT"); val pctStep = tok("PCTSTEP", 10.0) / 100.0
        // PCTMAX_<pct>: the highest percentage (default 130). PCTMAX_100 = the card only lowers (on lows) and comes back
        // up to 100 %, never above: a safety card, not an insulin booster.
        val pctMax = tok("PCTMAX", 130.0) / 100.0
        // NOISEGUARD: a noisy sensor (mean jump between minutes over NGTHR_<mg/dL>, default 4, in the last 15 min): no SMB
        // and the temp basal at most the profile basal until it is quiet again. The loop does not chase noise.
        val noiseGuard = prefsText.contains("NOISEGUARD"); val noiseThr = tok("NGTHR", 4.0); var noisyMin = 0
        // LBFAST: when the last two basal cards moved the basal the same way, the next one comes after 2 days, not LBEVERY.
        val lbFast = prefsText.contains("LBFAST"); val basalDirs = ArrayList<Int>(); var nextBasalDay = tok("LBEVERY", 4.0).toInt()
        var lastLoopBg: Double? = null; var lastAct = 0.0
        var mealPtr = 0
        val out = JSONArray()
        val replayTokens = prefsText.split(Regex("[,\\s]+")).filter { it.isNotBlank() }.toSet()
        val causalFilter = replayTokens.contains("LACAUSE")
        val crAudit = replayTokens.contains("CRAUDIT")
        val wAttr = replayTokens.contains("WATTR")
        val laProtect = replayTokens.contains("LAPROTECT")
        val stage0 = replayTokens.contains("LSTAGE0")
        val lisf2 = replayTokens.contains("LISF2")
        val lcr3 = replayTokens.contains("LCR3")
        val lexpl = replayTokens.contains("LEXPL")
        val shapeAudit = replayTokens.contains("SHAPEAUDIT")
        val parabolaExperiment = ParabolaReplayAudit(replayTokens, wAttr)
        val checks = WeightChecks(replayTokens, t0, causalFilter)
        val weightTrace = checks.trace
        val weightPair = if ("WPAIR" in replayTokens) WeightExamRandom(tok("SEED", 1.0).toLong(), days * 1440) else null
        require(!lcr3 || causalFilter) { "LCR3 requires LACAUSE for causal exclusions" }
        require(!lexpl || (causalFilter && crAudit && stage0 && lisf2 && lcr3 && wAttr)) {
            "LEXPL requires LACAUSE, CRAUDIT, LSTAGE0, LISF2, LCR3 and WATTR"
        }
        require(!wAttr || causalFilter) { "WATTR requires LACAUSE for causal-window exclusions" }
        class WAttrTick(
            val t: Long, val day: Int, val weight: String?, val impactPct: Double, val clamped: Boolean,
            val actualUnits: Double, val plusUnits: Double, val minusUnits: Double, val isf: Double,
            val afterHypo: Boolean, val afterManual: Boolean, val afterMeal: Boolean, val mealBolus: Boolean,
            val oldCannula: Boolean, val sensorGap: Boolean, val falseLow: Boolean, val illness: Boolean,
            val activity: Boolean, val tempTarget: Boolean, val noisy: Boolean
        )
        class WAttrEvent(val t: Long, val day: Int, val weight: String, val direction: String, val miss: String, val explainedPct: Double)
        val wAttrTicks = ArrayList<WAttrTick>()
        val wAttrEvents = ArrayList<WAttrEvent>()
        val wAttrOtherProposalTimes = ArrayList<Long>()
        var wAttrBlockedClean = 0; var wAttrBlockedOther = 0; var wAttrCrossings = 0
        val lexplCardReports = ArrayList<String>()
        var lexplBasalSummary = "not-run"
        var lastWAttrBg: Double? = null
        val require3Days = prefsText.contains("LADAYS")
        val pctBack = prefsText.contains("LAPCTBACK")
        fun rowDay(r: JSONObject) = ((r.getLong("t") - t0) / 86_400_000L).toInt()
        fun weightValue(w: AisfWeights, name: String): Double = when (name) {
            "acce" -> w.acce; "brake" -> w.brake; "pp" -> w.pp; "dura" -> w.dura; "lower" -> w.lower; else -> w.higher
        }
        fun withWeight(w: AisfWeights, name: String, value: Double): AisfWeights = when (name) {
            "acce" -> w.copy(acce = value); "brake" -> w.copy(brake = value); "pp" -> w.copy(pp = value);
            "dura" -> w.copy(dura = value); "lower" -> w.copy(lower = value); else -> w.copy(higher = value)
        }
        fun weightStep(name: String) = when (name) { "acce" -> 0.01; "brake" -> 0.02; "pp" -> 0.001; "dura" -> 0.10; else -> 0.02 }
        fun sensitivityWith(weights: AisfWeights, bg: List<GV>, bgTimes: LongArray, at: Long, tick: JSONObject): Double {
            val saved = aw
            aw = weights
            return try { autoIsf321Sens(bg, bgTimes, at, tick) } finally { aw = saved }
        }
        fun distinctDays(rows: List<JSONObject>) = rows.map { rowDay(it) }.distinct().size
        fun enoughDays(rows: List<JSONObject>, minimum: Int = 3) = !require3Days || distinctDays(rows) >= minimum
        fun priorEvent(now: Long, minutes: Long, key: String): Boolean {
            for (i in out.length() - 1 downTo 0) {
                val r = out.getJSONObject(i)
                if ((now - r.getLong("t")) / minute > minutes) break
                if (r.optDouble(key, 0.0) > 0.0 || r.optBoolean(key)) return true
            }
            return false
        }
        fun hasSensorGap(rows: List<JSONObject>): Boolean =
            rows.any { it.optBoolean("sensorGap") } ||
                rows.zipWithNext().any { (a, b) -> b.getLong("t") - a.getLong("t") > 5 * minute }
        fun cleanDuraRow(r: JSONObject): Boolean = !causalFilter ||
            !(r.optBoolean("afterMeal") || r.optBoolean("afterHypo") || r.optBoolean("afterInsulin") ||
                r.optBoolean("oldCannula") || r.optBoolean("sensorGap") ||
                r.optBoolean("falseLow") || r.optBoolean("illness") || r.optBoolean("activity"))
        var failed = 0; var gapSkipped = 0
        val end = t0 + days * 86_400_000L
        var t = t0
        var manThisTick = 0.0
        var mealThisTick = 0.0; var hypoThisTick = 0.0

        // Learner basal advisor (same method as advisor v3): clock hours with no meal 5 h before and no meal inside,
        // glucose 3.9-12 at the start; need = insulin acting in the hour + glucose change / ISF - hypo carbs / CR.
        // Median per hour from >= 3 hours = "measured"; step limited to +-20 % of the current value; other hours stay.
        val learnB = prefsText.contains("LEARNB")
        val lbEvery = tok("LBEVERY", 4.0).toInt()
        val lbDays = tok("LBDAYS", 14.0).toInt()
        val kern5 = DoubleArray(61) { j -> iobLeft(5.0 * j).first - iobLeft(5.0 * (j + 1)).first }
        var lbCards = 0
        // LEARNB2 = v2: an hour changes only when its need is >10 % away on two cards in a row (same side); the need of
        // an hour is smoothed with its neighbours; a SHIFT detector looks at the last 7 days: if the whole day needs
        // >10 % more or less on two cards in a row, all hours move together (up to +-15 %).
        val lb2 = prefsText.contains("LEARNB2")
        val lastDir = IntArray(24); var lastShift = 0; val upCount = IntArray(24)
        val lb3 = prefsText.contains("LEARNB3"); val lb5 = prefsText.contains("LEARNB5"); val lbFill = prefsText.contains("LBFILL"); val lbFill2 = prefsText.contains("LBFILL2"); val lbMin = tok("LBMIN", 0.0).toInt()
        val lbLowMax = tok("LBLOWMAX", 0.0).toInt()
        // LBTAIL: the basal card also uses meal tails - an hour that starts 3 h or more after a meal with no carbs on board
        // (the loop's COB is 0), only in a meal block whose CR the CR card does not want changed (LACR), else a missed
        // meal bolus would read as missing basal. An hour with tails needs LBTAILMIN_<n> windows (default 5). Hours with
        // no window at all still take the value between the nearest measured hours (LBFILL2).
        val lbTail = prefsText.contains("LBTAIL"); val lbTailMin = tok("LBTAILMIN", 5.0).toInt()
        var tailBlockOk = booleanArrayOf(true, true, true)
        val tailHours = BooleanArray(24)
        fun hourNeeds(w: Int, audit: Boolean = false): Array<ArrayList<Double>> {
            val n = out.length(); val s0 = n - w
            val bg = DoubleArray(w); val ins = DoubleArray(w); val meal = DoubleArray(w); val hypo = DoubleArray(w)
            val hr = IntArray(w); val mn = IntArray(w); val canOld = BooleanArray(w); val cob = DoubleArray(w)
            fun num(r: JSONObject, k: String) = r.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }
            for (i in 0 until w) {
                val r = out.getJSONObject(s0 + i)
                bg[i] = r.optDouble("bg", Double.NaN); meal[i] = num(r, "meal"); hypo[i] = num(r, "hypo"); cob[i] = num(r, "cob")
                val z = Instant.ofEpochMilli(r.getLong("t")).atZone(tz); hr[i] = z.hour; mn[i] = z.minute
                canOld[i] = lb5 && r.optDouble("can", 0.0) > 72.0
                val nx = if (i + 1 < w) out.getJSONObject(s0 + i + 1) else r
                ins[i] = num(nx, "deliv") * 5 / 60 + num(r, "units") + num(r, "man")
            }
            val act = DoubleArray(w) { k -> var a = 0.0; for (j in 0..minOf(60, k)) a += ins[k - j] * kern5[j]; a }
            val since = IntArray(w); var last = -100000
            for (k in 0 until w) { if (meal[k] > 0) last = k; since[k] = (k - last) * 5 }
            val needs = Array(24) { ArrayList<Double>() }
            java.util.Arrays.fill(tailHours, false)
            val auditCounts = linkedMapOf<String, Int>()
            fun auditReject(reason: String) { if (audit) auditCounts[reason] = (auditCounts[reason] ?: 0) + 1 }
            var auditCandidates = 0; var auditAccepted = 0
            val auditDays = HashSet<Int>()
            val enoughWindowDays = !require3Days || distinctDays((s0 until n).map { out.getJSONObject(it) }.takeLast(minOf(w, 7 * 288))) >= 3
            for (k in 60 until w - 12) {
                // LEARNB5: hours with a cannula older than 72 h are not used (user rule 19.11).
                if (audit) auditCandidates++
                val evidenceRows = (k until k + 13).map { out.getJSONObject(s0 + it) }
                val reason = when {
                    causalFilter && hasSensorGap(evidenceRows) -> "sensor-gap"
                    canOld[k] || canOld[k + 12] -> "old-cannula"
                    causalFilter && evidenceRows.any { !isBasalEvidenceRow(it) } -> {
                        when {
                            evidenceRows.any { it.optBoolean("oldCannula") } -> "old-cannula"
                            evidenceRows.any { it.optBoolean("afterHypo") || it.optDouble("hypo", 0.0) > 0.0 } -> "hypo-rebound"
                            evidenceRows.any { it.optBoolean("activity") } -> "activity"
                            evidenceRows.any { it.optBoolean("illness") } -> "illness"
                            evidenceRows.any { it.optBoolean("falseLow") } -> "false-low"
                            else -> "causal-filter"
                        }
                    }
                    mn[k] != 0 -> "not-hour-boundary"
                    (since[k] < 300 && !(lbTail && since[k] in 180 until 300 && cob[k] < 0.5 && tailBlockOk[blockOf(hr[k])])) -> "meal-window"
                    bg[k].isNaN() || bg[k + 12].isNaN() -> "missing-bg"
                    bg[k] !in 70.0..216.0 -> "bg-out-of-range"
                    (k until k + 12).any { meal[it] > 0 } -> "meal-in-window"
                    else -> null
                }
                if (reason != null) { auditReject(reason); continue }
                if (!enoughWindowDays) { auditReject("insufficient-days"); continue }
                val tail = lbTail && since[k] in 180 until 300 && cob[k] < 0.5 && tailBlockOk[blockOf(hr[k])]
                if (tail) tailHours[hr[k]] = true
                var a = 0.0; for (j in k until k + 12) a += act[j]
                var hy = 0.0; for (j in maxOf(0, k - 6) until k + 12) hy += hypo[j]
                needs[hr[k]].add(a + (bg[k + 12] - bg[k]) / isfP - hy / icP)
                if (audit) { auditAccepted++; auditDays.add(rowDay(out.getJSONObject(s0 + k))) }
            }
            if (audit) {
                val rejected = auditCounts.values.sum()
                assertAuditReconciles("Basal-advanced", auditCandidates, auditAccepted, rejected)
                val minN = if (lbMin > 0) lbMin else if (lb5 && !lbFill) 4 else 3
                val measuredHour = BooleanArray(24) { h ->
                    needs[h].size >= (if (tailHours[h]) maxOf(minN, lbTailMin) else minN)
                }
                val eligibleHours = measuredHour.count { it }
                val fillRatioPossible = lbFill && eligibleHours >= 4
                val estimatedHours = if (fillRatioPossible) 24 - eligibleHours else if (lbFill2) {
                    (0 until 24).count { h ->
                        !measuredHour[h] &&
                            (1..23).any { d -> measuredHour[(h - d + 24) % 24] } &&
                            (1..23).any { d -> measuredHour[(h + d) % 24] }
                    }
                } else 0
                val dayGate = enoughWindowDays && auditDays.size >= (if (require3Days) 3 else 1)
                val gate = dayGate && (eligibleHours > 0 || estimatedHours > 0)
                if (lexpl) lexplBasalSummary =
                    "candidates=$auditCandidates accepted=$auditAccepted rejected=$rejected " +
                        "reasons=${auditCounts.entries.joinToString(",") { "${it.key}:${it.value}" }} " +
                        "days=${auditDays.size} eligibleHours=$eligibleHours estimatedHours=$estimatedHours " +
                        "gate=${if (gate) "PASS" else "FAIL"}"
                println("AIMI audit Basal: candidates=$auditCandidates accepted=$auditAccepted rejected=$rejected reasons=${auditCounts.entries.joinToString(",") { "${it.key}:${it.value}" }} days=${auditDays.size} eligibleHours=$eligibleHours estimatedHours=$estimatedHours thresholds=min:$minN,tail:${maxOf(minN, lbTailMin)} perHour=${(0 until 24).joinToString(",") { h -> "$h:${needs[h].size}/${if (tailHours[h]) maxOf(minN, lbTailMin) else minN}" }} gate=${if (gate) "PASS" else "FAIL"} reason=${if (!enoughWindowDays) "insufficient-days" else if (eligibleHours == 0 && estimatedHours == 0) "no-hour-meets-threshold" else "none"}")
            }
            return needs
        }
        fun med(a: List<Double>) = a.sorted()[a.size / 2]
        // LBTREND: a weekly trend card. Last 7 days vs the 14 days before: total insulin per day (TDD), time > 10 and
        // hypo carbs. TDD +10 % and time > 10 x1.5 (and > 8 %) -> all basal +10 %. TDD -10 % and hypo carbs x1.3 -> -10 %.
        val lbTrend = prefsText.contains("LBTREND")
        var lastTrendDay = -100; var lastTrendF = 1.0
        val lbTrend2 = prefsText.contains("LBTREND2")
        fun weekStats(from: Int, to: Int): DoubleArray {
            var ins = 0.0; var hi = 0; var hy = 0.0; var nn = 0
            fun num(r: JSONObject, k: String) = r.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }
            for (i in maxOf(0, from) until to) {
                val r = out.getJSONObject(i)
                ins += num(r, "deliv") * 5 / 60 + num(r, "units") + num(r, "man"); hy += num(r, "hypo")
                if (r.optDouble("bg", 0.0) > 180.0) hi++; nn++
            }
            val d = nn / 288.0
            return doubleArrayOf(ins / d, hi * 100.0 / maxOf(1, nn), hy / d)
        }
        fun learnBasal2(day: Int, blockIncreases: Boolean = false) {
            val needs = hourNeeds(minOf(out.length(), lbDays * 288), audit = true)
            val sb = StringBuilder(); var changed = 0
            if (lbTrend && day >= 21 && day - lastTrendDay >= 7) {
                val n = out.length()
                // LBTREND2: the base window never reaches back over the last trend card (no reaction to its own change),
                // and the same direction must show on two checks in a row.
                val baseFrom = if (lbTrend2 && lastTrendDay >= 0) maxOf(n - 21 * 288, n - (day - lastTrendDay) * 288) else n - 21 * 288
                val enough = !(lbTrend2 && n - 7 * 288 - baseFrom < 7 * 288)
                val now7 = weekStats(n - 7 * 288, n); val base = weekStats(baseFrom, n - 7 * 288)
                val f0 = if (!enough) 1.0 else when {
                    now7[0] > base[0] * 1.10 && now7[1] > base[1] * 1.5 && now7[1] > 8.0 -> 1.10
                    now7[0] < base[0] * 0.90 && now7[2] > base[2] * 1.3 -> 0.90
                    else -> 1.0
                }
                val f = if (!lbTrend2) f0 else if (f0 != 1.0 && f0 == lastTrendF) f0 else { lastTrendF = f0; 1.0 }
                if (f != 1.0 && !(blockIncreases && f > 1.0)) {
                    lastTrendF = 1.0
                    for (h in 0 until 24) profBasal[h] = Math.round(profBasal[h] * f * 100) / 100.0
                    lastTrendDay = day; lastDir.fill(0); upCount.fill(0)
                    println("AIMI replay: learner TREND card day $day: x$f (TDD ${"%.1f".format(base[0])}->${"%.1f".format(now7[0])}, >10 ${"%.1f".format(base[1])}->${"%.1f".format(now7[1])} %, hypo ${"%.0f".format(base[2])}->${"%.0f".format(now7[2])} g), total ${"%.2f".format(profBasal.sum())}")
                    return
                } else if (f > 1.0 && blockIncreases) {
                    lastTrendF = 1.0
                    println("AIMI audit LAPROTECT: blocked positive basal trend proposal on day $day")
                }
            }
            // shift detector on the last 7 days
            val n7 = hourNeeds(minOf(out.length(), 7 * 288))
            val ratios = (0 until 24).filter { n7[it].size >= 2 }.map { med(n7[it]) / profBasal[it] }
            val ratio = if (ratios.size >= 5) med(ratios) else 1.0
            val dirS = if (ratio > 1.10) 1 else if (ratio < 0.90) -1 else 0
            if (!lb3 && !lb5 && dirS != 0 && dirS == lastShift) {
                val f = ratio.coerceIn(0.85, 1.15)
                if (blockIncreases && f > 1.0) {
                    sb.append(" SHIFT blocked-positive x%.2f".format(f)); lastShift = 0
                } else {
                    for (h in 0 until 24) profBasal[h] = Math.round(profBasal[h] * f * 100) / 100.0
                    sb.append(" SHIFT x%.2f".format(f)); changed = 24; lastShift = 0
                    lastDir.fill(0)
                }
            } else {
                lastShift = if (blockIncreases && dirS > 0) 0 else dirS
                // LBMIN_<n>: clean hour windows needed to call an hour "measured" (user 19.11: 2).
                val minN = if (lbMin > 0) lbMin else if (lb5 && !lbFill) 4 else 3
                val own = DoubleArray(24) { if (needs[it].size >= (if (tailHours[it]) maxOf(minN, lbTailMin) else minN)) med(needs[it]) else Double.NaN }
                // LBFILL: hours with no data follow the measured hours - the median ratio estimate/profile of the measured
                // hours, half of it per step, with the same 2-card rule ("estimate" hours in the app).
                val measuredRatios = (0 until 24).filter { !own[it].isNaN() }.map { own[it] / profBasal[it] }
                val fillRatio = if (lbFill && measuredRatios.size >= 4) med(measuredRatios) else Double.NaN
                for (h in 0 until 24) {
                    val v: Double
                    if (own[h].isNaN()) {
                        // LBFILL2: an hour with no data takes the value between the nearest measured hours before and
                        // after it (over midnight too), not one ratio for all - an hour set too high comes down.
                        val prevH = (1..23).firstOrNull { !own[(h - it + 24) % 24].isNaN() }
                        val nextH = (1..23).firstOrNull { !own[(h + it) % 24].isNaN() }
                        if (lbFill2 && prevH != null && nextH != null) {
                            val a = own[(h - prevH + 24) % 24]; val b = own[(h + nextH) % 24]
                            v = a + (b - a) * prevH / (prevH + nextH).toDouble()
                        } else {
                            if (fillRatio.isNaN()) { lastDir[h] = 0; continue }
                            v = profBasal[h] * fillRatio
                        }
                    } else {
                        val nb = listOf(own[(h + 23) % 24], own[(h + 1) % 24]).filter { !it.isNaN() }
                        v = if (nb.isEmpty()) own[h] else 0.5 * own[h] + 0.5 * nb.average()
                    }
                    // LEARNB3: no shift detector; asymmetric - lower after 2 cards at -10 %, raise only after 3 cards at
                    // +15 % and only if the last 7 days had no sensor value < 3.9 within 2 h of this hour.
                    // LEARNB5: the same rule both ways (+-10 % on 2 cards in a row), a raise is still blocked by many lows near
                    // the hour, and each step goes only half way to the estimate (noise does not push it around).
                    val strict = lb3 && !lb5
                    val dir = if (v > profBasal[h] * (if (strict) 1.15 else 1.10)) 1 else if (v < profBasal[h] * 0.90) -1 else 0
                    val lowNear = (lb3 || lb5) && dir == 1 && run {
                        // LBLOWMAX_<n>: a raise is blocked when more than n five-minute readings < 3.9 were within +-2 h of
                        // this hour in the last 7 days (default 0 = any low blocks, LEARNB3).
                        val n = out.length(); var cnt = 0
                        for (i in maxOf(0, n - 7 * 288) until n) {
                            val r = out.getJSONObject(i); val hh = Instant.ofEpochMilli(r.getLong("t")).atZone(tz).hour
                            val dh = minOf((hh - h + 24) % 24, (h - hh + 24) % 24)
                            if (dh <= 2 && r.optDouble("bg", 200.0) < 70.0) cnt++
                        }
                        cnt > lbLowMax
                    }
                    val need = if (strict && dir == 1) 3 else 2
                    if (dir == 1 && (lowNear || blockIncreases)) { lastDir[h] = 0; upCount[h] = 0; continue }
                    if (dir != 0 && dir == lastDir[h]) upCount[h]++ else upCount[h] = if (dir != 0) 1 else 0
                    if (dir != 0 && upCount[h] >= need) {
                        val target = if (lb5) profBasal[h] + 0.5 * (v - profBasal[h]) else v
                        val nv = Math.round(target.coerceIn(profBasal[h] * 0.8, profBasal[h] * 1.2) * 100) / 100.0
                        if (lb5 && nv != profBasal[h]) wAttrOtherProposalTimes.add(t)
                        sb.append(" %02d:%.2f->%.2f".format(h, profBasal[h], nv)); profBasal[h] = nv; changed++; lastDir[h] = 0; upCount[h] = 0
                    } else lastDir[h] = dir
                }
            }
            lbCards++
            println("AIMI replay: learner basal card v2 day $day: $changed hours changed, total ${"%.2f".format(profBasal.sum())} U/day (shift ratio ${"%.2f".format(ratio)});$sb")
            if (learnCr > 0.0) {
                val r = profBasal.sum() / basalStart
                val proposedCr = (icP / (1 + learnCr * (r - 1))).coerceIn(icP * 0.75, icP * 1.25)
                if (!blockIncreases || proposedCr >= icNow) icNow = proposedCr
                else println("AIMI audit LAPROTECT: blocked stronger CR proposal on day $day")
                println("AIMI replay: learner CR day $day: basal x${"%.2f".format(r)} -> CR ${"%.1f".format(icNow)} (profile ${"%.1f".format(icP)})")
            }
        }
        // LEARNCR2: the meal CR learns from what happened after the meals of the last 7 days (>= 13 g, at least 6 meals).
        // A meal is "high" when the sensor went over 10 mmol/L 90-240 min after it, "low" when it went under 3.9 within
        // 240 min. Many lows (>= 25 %) -> CR weaker by 7 %; many highs (>= 40 %) with few lows (<= 10 %) -> CR stronger by
        // 7 %. Both ways, kept within 0.75-1.25 of the profile CR. Runs with the basal card, every LBEVERY days at 06:00.
        val learnCr2 = prefsText.contains("LEARNCR2")
        fun learnCrFromMeals(day: Int) {
            val nowT = out.getJSONObject(out.length() - 1).getLong("t")
            val rows = (0 until out.length()).map { out.getJSONObject(it) }.filter { it.getLong("t") >= nowT - 7 * 86_400_000L && it.has("bg") }
            val meals = rows.filter { it.optDouble("meal", 0.0) >= 13.0 && it.getLong("t") <= nowT - 240 * minute }
            if (meals.size < 6) return
            var highs = 0; var lows = 0
            for (m in meals) {
                val tm = m.getLong("t")
                val w = rows.filter { it.getLong("t") in tm..(tm + 240 * minute) }
                if (w.any { it.getDouble("bg") < 70.2 }) lows++
                else if (w.filter { it.getLong("t") >= tm + 90 * minute }.any { it.getDouble("bg") > 180.0 }) highs++
            }
            val hf = highs.toDouble() / meals.size; val lf = lows.toDouble() / meals.size
            val old = icNow
            if (lf >= 0.25) icNow = minOf(icNow * 1.07, icP * 1.25)
            else if (hf >= 0.40 && lf <= 0.10) icNow = maxOf(icNow / 1.07, icP * 0.75)
            println("AIMI replay: learner CR2 day $day: ${meals.size} meals, high ${"%.0f".format(hf * 100)} %, low ${"%.0f".format(lf * 100)} % -> CR ${"%.1f".format(old)} -> ${"%.1f".format(icNow)}")
        }
        fun learnCrBlocks(day: Int) {
            val nowT = out.getJSONObject(out.length() - 1).getLong("t")
            val rows = (0 until out.length()).map { out.getJSONObject(it) }.filter { it.getLong("t") >= nowT - 7 * 86_400_000L && it.has("bg") }
            val meals = rows.filter { it.optDouble("meal", 0.0) >= 13.0 && it.getLong("t") <= nowT - 240 * minute }
            val sb = StringBuilder()
            for (b in 0..2) {
                val mb = meals.filter { blockOf(hourOf(it.getLong("t"))) == b }
                if (mb.size < 4) { sb.append(" b$b n=${mb.size}"); continue }
                var highs = 0; var lows = 0; var used = 0
                for (m in mb) {
                    val tm = m.getLong("t")
                    // LEARNCRM2: a meal right after a hypo treatment (3 h) says nothing about the CR: left out. A high counts
                    // only 2-4 h after the meal and with no low up to 6 h after it.
                    if (learnCrm2 && rows.any { it.getLong("t") in (tm - 180 * minute) until tm && it.optDouble("hypo", 0.0) > 0.0 }) continue
                    used++
                    val w = rows.filter { it.getLong("t") in tm..(tm + 240 * minute) }
                    if (w.any { it.getDouble("bg") < 70.2 }) lows++
                    else if (learnCrm2) {
                        val after = rows.filter { it.getLong("t") in tm..(tm + 360 * minute) }
                        if (after.none { it.getDouble("bg") < 70.2 } && w.filter { it.getLong("t") >= tm + 120 * minute }.any { it.getDouble("bg") > 180.0 }) highs++
                    } else if (w.filter { it.getLong("t") >= tm + 90 * minute }.any { it.getDouble("bg") > 180.0 }) highs++
                }
                if (used < 4) { sb.append(" b$b used=$used"); continue }
                val hf = highs.toDouble() / used; val lf = lows.toDouble() / used
                if (lf >= 0.25) crBlock[b] = minOf(crBlock[b] * 1.07, 1.25)
                else if (hf >= 0.40 && lf <= 0.10) crBlock[b] = maxOf(crBlock[b] / 1.07, 0.75)
                sb.append(" b$b n=${mb.size} hi ${"%.0f".format(hf * 100)} lo ${"%.0f".format(lf * 100)} x${"%.2f".format(crBlock[b])}")
            }
            println("AIMI replay: learner CRM day $day:$sb")
        }
        fun pctCardRun(day: Int) {
            val n = out.length()
            if (n < 17 * 288) return
            fun rowTdd(o: JSONObject) = o.optDouble("units", 0.0) + o.optDouble("man", 0.0) + o.optDouble("deliv", 0.0) * 5.0 / 60.0
            val last = (n - 3 * 288 until n).map { out.getJSONObject(it) }
            val before = (n - 17 * 288 until n - 3 * 288).map { out.getJSONObject(it) }
            val bgs = last.mapNotNull { if (it.has("bg")) it.getDouble("bg") else null }
            if (bgs.size < 600) return
            val hi = bgs.count { it > 180.0 } * 100.0 / bgs.size; val lo = bgs.count { it < 70.0 } * 100.0 / bgs.size
            val tddNow = last.sumOf { rowTdd(it) } / 3.0; val tddBefore = before.sumOf { rowTdd(it) } / 14.0
            val rise = if (tddBefore > 0) tddNow / tddBefore - 1.0 else 0.0
            val hypoNow = last.sumOf { it.optDouble("hypo", 0.0) } / 3.0; val hypoBefore = before.sumOf { it.optDouble("hypo", 0.0) } / 14.0
            val upOk = !pctStrict || (lo <= 2.0 && hypoNow <= hypoBefore)
            val old = pctNow
            pctLowStreak = if (lo > 4.0) pctLowStreak + 1 else 0
            val downNow = if (pctHys) (lo > 6.0 || pctLowStreak >= 2) else lo > 4.0
            if (downNow && pctNow > 0.8001) { pctNow = maxOf(0.8, pctNow - pctStep); pctDown++; pctLowStreak = 0 }
            else if (upOk && hi > 8.0 && lo <= 3.0 && (rise >= 0.15 || hi > 12.0) && pctNow < pctMax - 0.0001) { pctNow = minOf(pctMax, pctNow + pctStep); pctUp++ }
            if (pctNow != old) {
                wAttrOtherProposalTimes.add(t)
                val f = pctNow / old
                for (i in 0 until 24) profBasal[i] = Math.round(profBasal[i] * f * 100) / 100.0
                isfP /= f; icNow /= f; lastPctDay = day
            }
            println("AIMI replay: learner PCT day $day: high ${"%.1f".format(hi)} % low ${"%.1f".format(lo)} % TDD ${"%.1f".format(tddNow)} vs ${"%.1f".format(tddBefore)} -> ${"%.0f".format(old * 100)} -> ${"%.0f".format(pctNow * 100)} %")
        }
        // LEARNDURA: the learner's dura card, every LBEVERY days at 06:00 with the basal card, last 7 days. "Flat high" =
        // a 5 min reading over 10 mmol/L that ends 30 min all over 10 and within 1 mmol/L (what dura acts on). Flat highs
        // >= 2 % of the time with lows (< 3.9) <= 3 % -> dura +0.25 (max 2.0); lows > 4 % -> dura -0.25 (min 0.25).
        val learnDura = prefsText.contains("LEARNDURA")
        fun learnDuraCard(day: Int, blockIncreases: Boolean = false) {
            val n = out.length()
            val rows = (maxOf(0, n - 7 * 288) until n).map { out.getJSONObject(it) }
            val valid = rows.filter { it.has("bg") && cleanDuraRow(it) }
            val lowRows = if (laProtect) rows.filter { isProtectionRow(it, t0) } else valid
            // Require five distinct days of valid low-protection evidence. Flat-high evidence remains causal-filtered.
            if (lowRows.size < 5 * 12 || lowRows.map { rowDay(it) }.distinct().size < 5) return
            if (!laProtect && (valid.size < 5 * 12 || valid.map { rowDay(it) }.distinct().size < 5)) return
            var flat = 0; var flatDenom = 0
            for (i in 6 until rows.size) {
                val w = rows.subList(i - 6, i + 1)
                if (w.all { it.has("bg") && cleanDuraRow(it) }) {
                    val values = w.map { it.getDouble("bg") }
                    flatDenom++
                    if (values.all { it > 180.0 } && values.max() - values.min() < 18.0) flat++
                }
            }
            if (flatDenom == 0 && !laProtect) return
            val flatPct = if (flatDenom == 0) 0.0 else flat * 100.0 / flatDenom
            val lowPct = lowRows.count { it.getDouble("bg") < 70.0 } * 100.0 / lowRows.size
            val old = aw.dura
            if (lowPct > 4.0) aw = aw.copy(dura = maxOf(0.25, aw.dura - 0.25))
            else if (!blockIncreases && flatDenom > 0 && flatPct >= 2.0 && lowPct <= 3.0) aw = aw.copy(dura = minOf(2.0, aw.dura + 0.25))
            println("AIMI replay: learner DURA day $day: valid days ${lowRows.map { rowDay(it) }.distinct().size}/7, flat high ${"%.1f".format(flatPct)} %, protection lows ${"%.1f".format(lowPct)} % -> dura ${"%.2f".format(old)} -> ${"%.2f".format(aw.dura)}")
        }
        fun learnBasal(day: Int, blockIncreases: Boolean = false) {
            if (lb2 || lb3 || lb5) { learnBasal2(day, blockIncreases); return }
            val n = out.length(); val w = minOf(n, lbDays * 288); val s0 = n - w
            val windowRows = (s0 until n).map { out.getJSONObject(it) }
            val enoughBasalDays = !require3Days || distinctDays(windowRows.takeLast(minOf(windowRows.size, 7 * 288))) >= 3
            val bg = DoubleArray(w); val ins = DoubleArray(w); val meal = DoubleArray(w); val hypo = DoubleArray(w)
            val hr = IntArray(w); val mn = IntArray(w)
            fun num(r: JSONObject, k: String) = r.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }
            for (i in 0 until w) {
                val r = out.getJSONObject(s0 + i)
                bg[i] = r.optDouble("bg", Double.NaN); meal[i] = num(r, "meal"); hypo[i] = num(r, "hypo")
                val z = Instant.ofEpochMilli(r.getLong("t")).atZone(tz); hr[i] = z.hour; mn[i] = z.minute
                val nx = if (i + 1 < w) out.getJSONObject(s0 + i + 1) else r
                ins[i] = num(nx, "deliv") * 5 / 60 + num(r, "units") + num(r, "man")
            }
            val act = DoubleArray(w) { k -> var a = 0.0; for (j in 0..minOf(60, k)) a += ins[k - j] * kern5[j]; a }
            val since = IntArray(w); var last = -100000
            for (k in 0 until w) { if (meal[k] > 0) last = k; since[k] = (k - last) * 5 }
            val needs = Array(24) { ArrayList<Double>() }
            val auditCounts = linkedMapOf<String, Int>()
            fun auditReject(reason: String) { auditCounts[reason] = (auditCounts[reason] ?: 0) + 1 }
            var auditCandidates = 0; var auditAccepted = 0
            val auditDays = HashSet<Int>()
            for (k in 60 until w - 12) {
                auditCandidates++
                val evidenceRows = (k until k + 13).map { out.getJSONObject(s0 + it) }
                val reason = when {
                    causalFilter && hasSensorGap(evidenceRows) -> "sensor-gap"
                    mn[k] != 0 -> "not-hour-boundary"
                    since[k] < 300 -> "meal-window"
                    causalFilter && evidenceRows.any { !isBasalEvidenceRow(it) } -> {
                        when {
                            evidenceRows.any { it.optBoolean("oldCannula") } -> "old-cannula"
                            evidenceRows.any { it.optBoolean("afterHypo") || it.optDouble("hypo", 0.0) > 0.0 } -> "hypo-rebound"
                            evidenceRows.any { it.optBoolean("activity") } -> "activity"
                            evidenceRows.any { it.optBoolean("illness") } -> "illness"
                            evidenceRows.any { it.optBoolean("falseLow") } -> "false-low"
                            else -> "causal-filter"
                        }
                    }
                    bg[k].isNaN() || bg[k + 12].isNaN() -> "missing-bg"
                    bg[k] !in 70.0..216.0 -> "bg-out-of-range"
                    (k until k + 12).any { meal[it] > 0 } -> "meal-in-window"
                    else -> null
                }
                if (reason != null) { auditReject(reason); continue }
                if (!enoughBasalDays) { auditReject("insufficient-days"); continue }
                var a = 0.0; for (j in k until k + 12) a += act[j]
                var hy = 0.0; for (j in maxOf(0, k - 6) until k + 12) hy += hypo[j]
                needs[hr[k]].add(a + (bg[k + 12] - bg[k]) / isfP - hy / icP)
                auditAccepted++; auditDays.add(rowDay(out.getJSONObject(s0 + k)))
            }
            val rejected = auditCounts.values.sum()
            assertAuditReconciles("Basal-classic", auditCandidates, auditAccepted, rejected)
            val eligibleHours = (0 until 24).count { needs[it].size >= 3 }
            val dayGate = enoughBasalDays && auditDays.size >= (if (require3Days) 3 else 1)
            val gate = dayGate && eligibleHours > 0
            println("AIMI audit Basal: candidates=$auditCandidates accepted=$auditAccepted rejected=$rejected reasons=${auditCounts.entries.joinToString(",") { "${it.key}:${it.value}" }} days=${auditDays.size} eligibleHours=$eligibleHours thresholds=min:3 perHour=${(0 until 24).joinToString(",") { h -> "$h:${needs[h].size}/3" }} gate=${if (gate) "PASS" else "FAIL"} reason=${if (!enoughBasalDays) "insufficient-days" else if (eligibleHours == 0) "no-hour-meets-threshold" else "none"}")
            if (!enoughBasalDays) return
            val sb = StringBuilder(); var changed = 0
            for (h in 0 until 24) {
                if (needs[h].size < 3) continue
                val med = needs[h].sorted()[needs[h].size / 2]
                val nv = (Math.round(med.coerceIn(profBasal[h] * 0.8, profBasal[h] * 1.2) * 100) / 100.0)
                if (blockIncreases && nv > profBasal[h]) continue
                if (Math.abs(nv - profBasal[h]) >= 0.02) { sb.append(" %02d:%.2f->%.2f".format(h, profBasal[h], nv)); profBasal[h] = nv; changed++ }
            }
            lbCards++
            println("AIMI replay: learner basal card day $day: $changed hours changed, total ${"%.2f".format(profBasal.sum())} U/day;$sb")
        }
        // LEARNALL: one card per LAGAP days. Causal filtering is conservative:
        // ambiguous lows and events contaminated by SMB, rebound, sensor, activity or cannula issues do not teach CR/ISF.
        val learnAll = prefsText.contains("LEARNALL"); val laGap = tok("LAGAP", 3.0).toInt(); var laLast = -99
        var pctRestoreStreak = 0
        require(!laProtect || learnAll) { "LAPROTECT requires LEARNALL so every learner proposal passes the protection interlock" }
        require(!laProtect || causalFilter) { "LAPROTECT requires LACAUSE so Dura flat-high evidence keeps its causal exclusions" }
        val laIsf = prefsText.contains("LAISF"); val laCr = prefsText.contains("LACR"); val isfStart = isfP
        val laCount = HashMap<String, Int>()
        fun laNote(card: String) { laCount[card] = (laCount[card] ?: 0) + 1 }
        fun isfSeen(): Pair<Double, Int>? {
            val n = out.length(); val w = minOf(n, 7 * 288); val s0 = n - w
            val rows = (s0 until n).map { out.getJSONObject(it) }
            val enoughIsfWindow = rows.size >= 7 * 288 / 2 && (!require3Days || enoughDays(rows))
            if (!enoughIsfWindow) {
                val candidates = rows.withIndex().filter { (i, r) ->
                    i >= 48 && i < rows.size - 36 &&
                        (r.optBoolean("manualCorrection") || r.optDouble("units", 0.0) > 0.0) &&
                        r.optDouble("bg", Double.NaN).let { !it.isNaN() && it > 180.0 }
                }
                val days = candidates.map { rowDay(it.value) }.distinct().size
                assertAuditReconciles("ISF-pre-scan", candidates.size, 0, candidates.size)
                println("AIMI audit ISF: candidates=${candidates.size} accepted=0 rejected=${candidates.size} reasons=insufficient-window:${candidates.size} days=$days gate=FAIL reason=pre-scan-insufficient-window")
                return null
            }
            val bg = DoubleArray(w); val ins = DoubleArray(w); val meal = DoubleArray(w); val hypo = DoubleArray(w); val hr = IntArray(w)
            fun num(r: JSONObject, k: String) = r.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }
            for (i in 0 until w) {
                val r = rows[i]
                bg[i] = r.optDouble("bg", Double.NaN); meal[i] = num(r, "meal"); hypo[i] = num(r, "hypo")
                hr[i] = hourOf(r.getLong("t"))
                val nx = if (i + 1 < w) rows[i + 1] else r
                ins[i] = num(nx, "deliv") * 5 / 60 + num(r, "units") + num(r, "man")
            }
            val act = DoubleArray(w) { k -> var a = 0.0; for (j in 0..minOf(60, k)) a += ins[k - j] * kern5[j]; a }
            val seen = ArrayList<Double>(); val seenDays = HashSet<Int>(); val isfRejected = linkedMapOf<String, Int>(); var auditCandidates = 0; var k = 72
            while (k < w - 72) {
                // A correction may be a manual bolus or an SMB; the SMB at k is the event being measured.
                val correction = (rows[k].optBoolean("manualCorrection") || num(rows[k], "units") > 0.0) &&
                    !bg[k].isNaN() && bg[k] > 180.0
                if (!correction) { k++; continue }
                auditCandidates++
                val window = k - 72..k + 72
                val windowRows = window.map { rows[it] }
                val rejection = when {
                    causalFilter && hasSensorGap(windowRows) -> "sensor-gap"
                    window.any { bg[it].isNaN() } -> "missing-bg"
                    window.any { rows[it].optBoolean("oldCannula") } -> "old-cannula"
                    isfHasLowInCausalWindow(bg, k) -> "low-in-response-window"
                    window.any { rows[it].optBoolean("activity") } -> "activity"
                    window.any { rows[it].optBoolean("illness") } -> "illness"
                    window.any { rows[it].optBoolean("falseLow") } -> "false-low"
                    (k - 36..k + 24).any { meal[it] > 0.0 } -> "meal"
                    // A distinct SMB in the six-hour causal window contaminates a correction candidate.
                    window.any { it != k && num(rows[it], "units") > 0.0 } -> "smb-within-6h"
                    // The candidate insulin is modeled in act[]; other manual boluses overlap it.
                    window.any { it != k && num(rows[it], "man") > 0.0 } -> "overlapping-bolus"
                    bg[k] - bg[k - 3] >= 18.0 -> "rising-glucose"
                    else -> null
                }
                if (rejection != null) {
                    isfRejected[rejection] = (isfRejected[rejection] ?: 0) + 1
                    k++; continue
                }
                var net = 0.0
                for (j in k until k + 36) net += act[j] - profBasal[hr[j]] / 12.0
                if (net >= 0.3) {
                    seen.add((bg[k] - bg[k + 36]) / net)
                    seenDays.add(rowDay(rows[k]))
                    k += 36
                } else {
                    isfRejected["insufficient-net"] = (isfRejected["insufficient-net"] ?: 0) + 1
                    k++
                }
            }
            val isfGate = seen.size >= 5 && (!require3Days || seenDays.size >= 3)
            val rejectedTotal = isfRejected.values.sum()
            assertAuditReconciles("ISF", auditCandidates, seen.size, rejectedTotal)
            println("AIMI audit ISF: candidates=$auditCandidates accepted=${seen.size} rejected=$rejectedTotal reasons=${isfRejected.entries.joinToString(",") { "${it.key}:${it.value}" }} days=${seenDays.size} gate=${if (isfGate) "PASS" else "FAIL"}")
            if (!isfGate) return null
            return Pair(seen.sorted()[seen.size / 2], seen.size)
        }
        fun crBlockVerdict(): IntArray {
            val res = IntArray(3)
            if (out.length() == 0) return res
            val nowT = out.getJSONObject(out.length() - 1).getLong("t")
            val allRows = (maxOf(0, out.length() - 8 * 288) until out.length()).map { out.getJSONObject(it) }
                .filter { it.getLong("t") >= nowT - 7 * 86_400_000L }
            val rows = allRows.filter { it.has("bg") }
            val meals = (if (causalFilter) allRows else rows).filter { it.optDouble("meal", 0.0) >= 13.0 && it.getLong("t") <= nowT - 360 * minute }
            for (b in 0..2) {
                var highs = 0; var lows = 0; var used = 0
                val usedDays = HashSet<Int>()
                val rejected = linkedMapOf<String, Int>()
                fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
                val candidates = meals.filter { blockOf(hourOf(it.getLong("t"))) == b }
                for (m in candidates) {
                    val tm = m.getLong("t")
                    val window = rows.filter { it.getLong("t") in tm..(tm + 360 * minute) }
                    val allWindow = allRows.filter { it.getLong("t") in tm..(tm + 360 * minute) }
                    if (causalFilter && hasSensorGap(allWindow)) {
                        reject("sensor-gap"); continue
                    }
                    if (causalFilter && allWindow.any { !it.has("bg") }) { reject("missing-bg"); continue }
                    if (if (causalFilter) allWindow.size < 72 || window.size < 72 else window.size < 72) {
                        reject("short-window"); continue
                    }
                    if (causalFilter && allWindow.any { it.optBoolean("oldCannula") }) { reject("old-cannula"); continue }
                    if (causalFilter && allWindow.any { it.optBoolean("activity") || it.optBoolean("illness") || it.optBoolean("falseLow") }) { reject("activity-illness-false-low"); continue }
                    val priorRows = if (causalFilter) allRows else rows
                    if (priorRows.any { it.getLong("t") in (tm - 120 * minute) until tm &&
                        hasRecentHypoEvidence(it.optDouble("bg", Double.NaN), it.optDouble("hypo", 0.0)) }) { reject("prior-hypo-rebound"); continue }
                    if (causalFilter && allRows.any { it.getLong("t") in (tm - 120 * minute) until tm &&
                        (it.optDouble("units", 0.0) > 0.0 || it.optDouble("man", 0.0) > 0.0) }) { reject("prior-insulin"); continue }
                    // Preserve the full six-hour post-meal SMB exclusion for CR attribution.
                    if (causalFilter && allWindow.any { it.getLong("t") in tm..(tm + 360 * minute) && it.optDouble("units", 0.0) > 0.0 }) { reject("smb-within-6h"); continue }
                    if (causalFilter && allWindow.any { it.getLong("t") in tm..(tm + 360 * minute) && it.optBoolean("manualCorrection") }) { reject("correction-within-6h"); continue }
                    if (causalFilter && !m.optBoolean("mealBolus")) { reject("missing-meal-bolus"); continue }
                    val w4 = window.filter { it.getLong("t") <= tm + 240 * minute }
                    val lowRows = w4.filter { it.getDouble("bg") < 70.2 }
                    if (causalFilter && lowRows.any { it.optString("hypoCause") != "meal_bolus" }) { reject("ambiguous-low"); continue }
                    used++; usedDays.add(rowDay(m))
                    if (lowRows.isNotEmpty()) { lows++; continue }
                    if (window.none { it.getDouble("bg") < 70.2 } &&
                        w4.any { it.getLong("t") >= tm + 120 * minute && it.getDouble("bg") > 180.0 }) highs++
                }
                val crGate = used >= 5 && (!require3Days || usedDays.size >= 3)
                val rejectedTotal = rejected.values.sum()
                assertAuditReconciles("CR-block-$b", candidates.size, used, rejectedTotal)
                println("AIMI audit CR block=$b: candidates=${candidates.size} accepted=$used rejected=$rejectedTotal reasons=${rejected.entries.joinToString(",") { "${it.key}:${it.value}" }} days=${usedDays.size} gate=${if (crGate) "PASS" else "FAIL"}")
                if (!crGate) continue
                val lf = lows.toDouble() / used; val hf = highs.toDouble() / used
                res[b] = if (lf >= 0.30) 1 else if (hf >= 0.40 && lf <= 0.10) -1 else 0
            }
            return res
        }
        fun learnAllCheck(day: Int) {
            if (day < 7 || day - laLast < laGap) return
            val n = out.length()
            val last3Rows = (maxOf(0, n - 3 * 288) until n).map { out.getJSONObject(it) }
            val enoughProtectionDays = !require3Days || enoughDays(last3Rows)
            val protectionDays = last3Rows.map { rowDay(it) }.distinct().size
            val protectionRows = if (laProtect) last3Rows.filter { isProtectionRow(it, t0) } else emptyList()
            val protectionValidDays = protectionRows.map { rowDay(it) }.distinct().size
            val protectionLowPct = if (protectionRows.isEmpty()) 0.0 else
                protectionRows.count { it.getDouble("bg") < 70.0 } * 100.0 / protectionRows.size
            val protectionDataReady = protectionValidDays >= 3
            val blockInsulinIncrease = laProtect && protectionBlocksInsulinIncrease(protectionValidDays, protectionLowPct)
            val allMeasuredLows = last3Rows.filter { it.has("bg") && it.getDouble("bg") < 70.0 }
            val protectionExcludedLows = allMeasuredLows.mapNotNull { row ->
                protectionExclusionReason(row, t0)?.let { it to row }
            }.groupingBy { it.first }.eachCount()
            val protectedLowCount = protectionRows.count { it.getDouble("bg") < 70.0 }
            val last3 = last3Rows.filter { it.has("bg") }
            val lo3 = if (last3.isEmpty()) 0.0 else last3.count { it.getDouble("bg") < 70.0 } * 100.0 / last3.size
            val percentageRows = if (!causalFilter) last3 else last3.filter { isPercentageLearningRow(it) }
            val percentageLowRows = if (!causalFilter) percentageRows.filter { it.getDouble("bg") < 70.0 }
                else percentageRows.filter { it.getDouble("bg") < 70.0 }
            val lo3Eligible = if (percentageRows.isEmpty()) 0.0 else percentageLowRows.size * 100.0 / percentageRows.size
            // LAPROTECT is a separate all-cause interlock. SMB-, rebound- and activity-related lows cannot teach the
            // percentage card, but remain visible to the insulin-increase interlock.
            val percentageLearningLowPct = lo3Eligible
            if (laProtect) println("AIMI audit LAPROTECT day=$day: rows=${protectionRows.size} validDays=$protectionValidDays/3 allLows=${allMeasuredLows.size} protectedLows=$protectedLowCount excluded=${protectionExcludedLows.entries.joinToString(",") { "${it.key}:${it.value}" }} lowRate=${"%.2f".format(protectionLowPct)} % gate=${if (blockInsulinIncrease) "BLOCK_INCREASES" else "OPEN"} reason=${if (!protectionDataReady) "insufficient-valid-days" else if (protectionLowPct > 3.0) "low-rate-over-3pct" else "none"}")
            // Run the read-only CR/ISF audit scans even when the overall three-day gate fails.
            // Their own gates still prevent proposals; this makes candidate/rejection counts visible.
            val isf = if (laIsf) isfSeen() else null
            val cr = if (laCr) crBlockVerdict() else IntArray(3)
            if (!enoughProtectionDays) {
                println("AIMI audit LEARNALL day=$day: protectionDays=$protectionDays/3 gate=FAIL reason=insufficient-days")
                return
            }
            pctRestoreStreak = if (pctBack && !blockInsulinIncrease && pctNow < 0.9999 && lo3Eligible <= 2.0)
                pctRestoreStreak + 1 else 0
            fun setPct(np: Double) {
                val f = np / pctNow; pctNow = np
                for (i in 0 until 24) profBasal[i] = Math.round(profBasal[i] * f * 100) / 100.0
                isfP /= f; icNow /= f
            }
            var card = ""
            val duraBefore = aw.dura; val basalBefore = profBasal.copyOf()
            when {
                // The percentage card moves down only for fasting or meal-bolus lows accepted by the causal filter.
                (if (laProtect) protectionLowPct else percentageLearningLowPct) > 4.0 && pctNow > 0.8001 -> { pctRestoreStreak = 0; setPct(maxOf(0.8, pctNow - 0.1)); card = "pct-" }
                // Restoring percentage or making any other insulin-increasing proposal is blocked above 3 %.
                percentageRestoreReady(pctBack, blockInsulinIncrease, pctNow, lo3Eligible, pctRestoreStreak) -> { pctRestoreStreak = 0; setPct(minOf(1.0, pctNow + 0.1)); card = "pct+" }
                isf != null && isf.first > isfP * 1.10 && isfP < isfStart * 1.25 -> { isfP = minOf(isfStart * 1.25, isfP * 1.07); card = "isf+" }
                cr.any { it == 1 } -> { val b = cr.indexOfFirst { it == 1 }; crBlock[b] = minOf(1.25, crBlock[b] * 1.07); card = "cr+$b" }
                else -> {
                    tailBlockOk = BooleanArray(3) { cr[it] == 0 }
                    if (learnB) { learnBasal(day, blockInsulinIncrease); if (!profBasal.contentEquals(basalBefore)) card = "basal" }
                    if (card == "") when {
                        !blockInsulinIncrease && cr.any { it == -1 } -> { val b = cr.indexOfFirst { it == -1 }; crBlock[b] = maxOf(0.75, crBlock[b] / 1.07); card = "cr-$b" }
                        !blockInsulinIncrease && isf != null && isf.first < isfP * 0.90 && lo3 <= 3.0 && isfP > isfStart * 0.75 -> { isfP = maxOf(isfStart * 0.75, isfP / 1.07); card = "isf-" }
                        else -> if (learnDura) { learnDuraCard(day, blockInsulinIncrease); if (aw.dura != duraBefore) card = "dura" }
                    }                }
            }
            if (card != "") {
                if ((laIsf && card.startsWith("isf")) || (laCr && card.startsWith("cr"))) wAttrOtherProposalTimes.add(t)
                laLast = day; laNote(card)
            }
            println("AIMI replay: learner ALL day $day: lows3 ${"%.1f".format(lo3)} % eligible lows ${"%.1f".format(lo3Eligible)} % isf seen ${isf?.let { "%.0f (n=%d)".format(it.first, it.second) } ?: "-"} profile ${"%.0f".format(isfP)} cr ${cr.joinToString("/")} x${crBlock.joinToString("/") { "%.2f".format(it) }} -> ${if (card == "") "no change" else card}")
        }
        fun basalIob(now: Long): Double {
            var sum = 0.0
            for (tb in chain.ownTemps) {
                if (tb.end < now - (dia * 3_600_000).toLong()) continue
                var p0 = maxOf(tb.start, now - (dia * 3_600_000).toLong()); val en = minOf(tb.end, now)
                while (p0 < en) {
                    val q = minOf(p0 + 5 * minute, en)
                    sum += (tb.rate - profBasal[hourOf(p0)]) * (q - p0) / 3_600_000.0 * iobLeft((now - (p0 + q) / 2) / 60_000.0).first
                    p0 = q
                }
            }
            return sum
        }
        fun giveBolus(now: Long, u: Double) {
            if (u <= 0.0) return
            chain.manual.add(Pair(now, u)); doses.add(Pair(now, u)); manThisTick += u
        }

        class Episode(val t0: Long) {
            var smb = 0.0; var highTemp = false; var rose = false; var newLow = false; var highMin = 0; var done = false
            val extra = ArrayList<Triple<Long, Double, Boolean>>()   // insulin above profile: time, units, from a temp basal
            val held = ArrayList<Pair<Long, Double>>()               // insulin AutoISF wanted but the guard held back
            var nadir = 999.0; var nadirT = 0L; var peak = 0.0; var peakT = 0L
            var treatBg = 0.0; var released = false; var meal = false; var sensorGap = false
        }
        fun effectAt(doses: List<Pair<Long, Double>>, at: Long) = doses.filter { it.first <= at }.sumOf { (dt, u) -> u * isfP * (1 - iobLeft((at - dt) / 60_000.0).first) }
        val episodes = ArrayList<Episode>()
        fun recordWeightTrace(
            audit: WeightTraceAudit, row: JSONObject, tick: JSONObject, rt: RT, liveVs: Double, chained: Chained,
            gs: GlucoseStatusAIMI, smbOk: Boolean, guardHold: Boolean, noisy: Boolean, devStreak: Int,
            t: Long, winV: List<GV>, winT: LongArray
        ) {
            val recentMeals = if (row.optBoolean("afterMeal")) allLogged.filter {
                t - it.t in 0..300 * minute && treatTimes.binarySearch(it.t) < 0
            } else emptyList()
            val simultaneousMealAndTreatment = row.optDouble("meal", 0.0) > 0.0 && row.optDouble("hypo", 0.0) > 0.0
            val unclearMeal = row.optBoolean("afterMeal") && (simultaneousMealAndTreatment ||
                recentMeals.size != 1 || recentMeals.any {
                    it.absorbedByCob > 0.0 && it.absorbedByMinRate >= it.absorbedByCob * 0.5
                })
            val lateBasalEligible = lateB > 0.0 && devStreak >= 2 && gs.glucose > 140.0 && gs.delta > 0 &&
                mealLog.any { (t - it.first) / minute in 90L..240L }
            try {
                observeWeightTrace(audit, row, tick, aw, rt, liveVs, chained.temp,
                    guardHold || hExp || nightSmbPct >= 0.0 || lateBasalEligible,
                    // High-specificity screen for abrupt noise above the simulator's routine white noise.
                    noisy || weightTraceNoise(winT, winV, t, 2.5 * noiseThr), unclearMeal,
                    treatmentFollowsNewLow(t, treatTimes.lastOrNull() ?: Long.MIN_VALUE / 2,
                        treatTimes.getOrNull(treatTimes.size - 2), winT, winV),
                    devStreak >= 2 && !row.optBoolean("afterMeal"), profBasal.toList(),
                    { weights, legacy -> autoIsf321Sens(winV, winT, t, tick, weights = weights, onLegacyBrake = legacy) },
                    { isf -> runTickAutoIsf(weightProbeEngine, tick, meta, t, chained, gs, smbOk, liveVs = isf) },
                    if (checks.shadow) { weights ->
                        autoIsf321Sens(winV, winT, t, tick, weights = weights, appSignal = gs)
                    } else null,
                    rounding = checks.rounding,
                    observeContext = checks.situations?.let { monitor ->
                        { frame, equivalent ->
                            val insulin = chained.iobArray.first()
                            val context = DecisionContext(
                                iob = insulin.iob, activity = insulin.activity, cob = tick.getDouble("cob"),
                                delta = gs.delta, shortDelta = gs.shortAvgDelta, longDelta = gs.longAvgDelta,
                                sensorAge = t - gs.date, meal = row.getBoolean("afterMeal"),
                                manual = row.getBoolean("afterManual"), smb = row.getBoolean("afterSmb"),
                                correction = row.getBoolean("manualCorrection") || priorEvent(t, 180, "manualCorrection"),
                                newMeal = row.getDouble("meal") > 0 || row.getDouble("man") > 0,
                                treatment = row.getDouble("hypo") > 0, exercise = row.getBoolean("activity"),
                                illness = row.getBoolean("illness"),
                                unreliable = row.getBoolean("sensorGap") || row.getBoolean("falseLow") ||
                                    frame.blocked == "noise",
                                profileIsf = tick.getJSONObject("prof").getDouble("isf")
                            )
                            checks.rounding?.observe(frame, context, monitor, equivalent) ?: monitor.observe(frame, context)
                        }
                    })
            } catch (ex: Exception) {
                audit.fail(ex)
            }
        }
        while (t < end) {
            val h = hourOf(t)
            val day = ((t - t0) / 86_400_000L).toInt()
            // Insulin given this minute: the running temp or the profile basal.
            val rateNow = chain.activeTemp(t)?.rate ?: profBasal[h]
            doses.add(Pair(t, rateNow / 60.0))
            // Insulin acting this minute (true curve).
            while (donePtr < doses.size && t - doses[donePtr].first >= (dia * 3_600_000).toLong()) donePtr++
            var acting = 0.0
            for (k in donePtr until doses.size) {
                val (dt, u) = doses[k]
                val m = (t - dt) / 60_000.0
                acting += u * (iobLeft(m - 1).first - iobLeft(m).first)
            }
            var carbsAbs = 0.0
            for (ml in eatenList) {
                val m = (t - ml.t) / 60_000.0
                if (m > ml.b + 1) continue
                carbsAbs += ml.eaten * (triCdf(m, ml.a, ml.b) - triCdf(m - 1, ml.a, ml.b))
            }
            eatenList.removeAll { (t - it.t) / 60_000.0 > it.b + 1 }
            val changed = day >= chgDay
            z += ((if (changed) kcr * chgKcr else kcr) * maxOf(0.0, 75.0 - g) - z) / 20.0
            val bodyNoise = rnd.nextGaussian() * noiseSd
            e = noisePhi * e + bodyNoise
            // CANCH_<h>: the cannula is changed every h hours; from 60 h it works worse (insulin acts down to 75 % at 96 h).
            val canAge = if (canEvery > 0) ((t - t0) / 3_600_000.0) % canEvery else 0.0
            val canF = if (canEvery > 0 && canAge > 60.0) 1.0 - 0.25 * minOf(1.0, (canAge - 60.0) / 36.0) else 1.0
            // Stress tests. DRIFT_<pct>: insulin need grows pct % per week (child growth). ILL_<day>: days day..day+2 insulin
            // works 30 % weaker. DAWN_<x>: liver output 04-08 h times x. ACT_<day>: from that day, every 7 days an active day -
            // insulin 30 % stronger 10-22 h and 20 % stronger the night after. CANFAIL_<n>: every n days a cannula failure,
            // insulin works half 14-20 h.
            val week = (t - t0) / (7 * 86_400_000.0)
            val driftF = 1.0 / (1.0 + stDrift / 100.0 * week)
            // ILL_<day>: illness from that day, ILLD_<n> days (default 3), insulin acts ILLF_<x> as strongly (default 0.7).
            val illF = if (stIll >= 0 && day in stIll until stIll + tok("ILLD", 3.0).toInt()) tok("ILLF", 0.7) else 1.0
            val actDay = stAct >= 0 && day >= stAct && (day - stAct) % 7 == 0
            val actNight = stAct >= 0 && day > stAct && (day - 1 - stAct) % 7 == 0 && h < 6
            val actF = if (actDay && h in 10..21) 1.3 else if (actDay && h >= 22 || actNight) 1.2 else 1.0
            val failF = if (stFail > 0 && day > 0 && day % stFail == 0 && h in 14..19) 0.5 else 1.0
            val stressF = driftF * illF * actF * failF
            val outlierFactor = if (stressTokens.outlierDay == day + 1) stressTokens.outlierMultiplier else 1.0
            val needNow = needBasal[h] * (if (h in 4..7) stDawn else 1.0) * (if (h in 10..17) stDay else 1.0) * outlierFactor
            g += isfT * needNow / 60.0 - isfT * dayFactor[day] * (if (changed) chgIsf else 1.0) * canF * stressF * acting + csfT * carbsAbs + z + e
            g = g.coerceIn(30.0, 450.0)
            // Sensor.
            sens += (g - sens) / 5.0
            val sensorNoise = rnd.nextGaussian() * 3.0
            var reading = sens + sensorNoise
            if (sens < 100.0) reading -= sBias * (100.0 - sens)
            val spike = if (rnd.nextDouble() < 0.001) if (rnd.nextBoolean()) 25.0 else -25.0 else 0.0
            if (spike != 0.0) reading += spike
            weightPair?.observeDisturbance(bodyNoise, sensorNoise, spike)
            // COMPRESS_<n>: n false night lows a week (sensor pressed, 0-6 h): the reading drops ~40 mg/dL for 20 min.
            if (stComp > 0 && h < 6 && t >= compUntil && compRnd.nextDouble() < stComp / (7.0 * 6 * 60)) compUntil = t + 20 * minute
            if (t < compUntil) reading = maxOf(45.0, reading - 40.0)
            reading = reading.coerceIn(39.0, 400.0)
            val sensorGapActive = isSensorGapActive(t)
            val sensorGapAffected = isSensorGapAffected(t)
            if (!sensorGapActive) { readT.add(t); readV.add(reading) }

            // Family: a low is treated with 6 g.
            // The family treats a low the sensor shows for 2 minutes (not a one-minute spike).
            if (!sensorGapActive && reading < 70.0 && readV.size > 1 && readV[readV.size - 2] < 70.0 && t - lastTreat >= 20 * minute) {
                // TREAT_<g>: fixed treatment size (default 6 g). TREATL: the learner's size - enough carbs to lift glucose
                // to ~5.5 after the fall still coming (the last 15 min trend for 15 more min) and a part of the active
                // insulin, at the profile carb sensitivity; 4-10 g, whole grams.
                val tg = if (treatL) {
                    val slope = if (readV.size > 15) (reading - readV[readV.size - 16]) / 3.0 else 0.0
                    var iobAll = basalIob(t)
                    for ((dt, u) in chain.manual + chain.ownSmb) iobAll += u * iobLeft((t - dt) / 60_000.0).first
                    val needMg = (99.0 - reading) + maxOf(0.0, -slope * 3) + maxOf(0.0, iobAll) * isfP * 0.3
                    Math.round((needMg / (isfP / icP)).coerceIn(4.0, 10.0)).toDouble()
                } else treatFix
                treatSum += tg
                eatenList.add(Meal(t, tg, tg, 10.0, 30.0))
                Logged(t, tg, tg).also { logged.add(it); allLogged.add(it) }; hypoThisTick += tg
                val last = episodes.lastOrNull()
                if (last == null || last.done || t - last.t0 > 45 * minute) episodes.add(Episode(t).also { it.treatBg = reading })
                lastTreat = t; nTreat++; corrAsked = false; treatBg = reading; treatTimes.add(t)
            }
            // Family: meals with a wizard bolus.
            while (mealPtr < meals.size && meals[mealPtr].t <= t) {
                val ml = meals[mealPtr]; mealPtr++
                // UNLOG_<pct>: pct % of meals are eaten but not entered (no carbs logged, no bolus).
                if (stUnlog > 0 && unRnd.nextDouble() * 100 < stUnlog) { eatenList.add(Meal(t, 0.0, ml.eaten, ml.a, ml.b)); nUnlog++; continue }
                if (ml.logged >= 13.0) mealLog.add(Pair(t, ml.logged))
                eatenList.add(Meal(t, ml.logged, ml.eaten, ml.a, ml.b))
                Logged(t, ml.logged, ml.logged).also { logged.add(it); allLogged.add(it) }
                nMeals++; mealThisTick += ml.logged
                val mealAfterHypo = t - lastTreat < 180 * minute
                val mealFalling = !sensorGapActive && readV.size > 15 && t - readT[readT.size - 16] <= 20 * minute && reading - readV[readV.size - 16] <= -5.4
                if (mealAudit && ml.logged >= 13.0) mealMarks.add(MealMark(t, mealAfterHypo, mealFalling))
                var iobAll = 0.0
                for ((dt, u) in chain.manual + chain.ownSmb) iobAll += u * iobLeft((t - dt) / 60_000.0).first
                val bIob = basalIob(t)
                val wizardBg = if (sensorGapActive) targetP else reading
                val bIobUsed = if (noIob && wizardBg < noIobBg) maxOf(bIob, 0.0) else bIob
                val fall15 = !sensorGapActive && readV.size > 15 && t - readT[readT.size - 16] <= 20 * minute && reading - readV[readV.size - 16] < -9.0
                val thrNow = if (smartL) smartThr else 81.0
                val waitNow = !sensorGapActive && (reading < thrNow || (smartL && fall15 && reading < thrNow + 18.0))
                if (smartS && waitNow) { pend = Pending(t, ml.logged, reading); nDelayed++; if (!sensorGapActive && smartL && ml.logged >= 13.0) mealWatch.add(MealWatch(t, reading, true)) }
                else {
                    if (!sensorGapActive && smartL && ml.logged >= 13.0) mealWatch.add(MealWatch(t, reading, false))
                    val icM = icAt(t)
                    val wiz = ml.logged / icM + (wizardBg - targetP) / isfP - iobAll - bIobUsed
                    val afterHypo = chainP > 0.0 && ml.logged >= 13.0 && t - lastTreat < 180 * minute
                    // SPLITTYPE: the family marks the meal fast or slow in the calculator (right 85 % of the time);
                    // a fast meal gets the whole bolus now, only a slow one is split.
                    val markedFast = splitType && (if (markRnd.nextDouble() < 0.85) ml.a < 100.0 else ml.a >= 100.0)
                    if (splitApp && ml.logged >= 13.0) {
                        val total = Math.round(maxOf(wiz, 0.0) / 0.05) * 0.05
                        val fastMark = if (markRnd.nextDouble() < 0.85) ml.a < 100.0 else ml.a >= 100.0
                        val risky = splitRisk >= 0.0 && (mealAfterHypo || mealFalling)
                        val share = if (risky) splitRisk else if (fastMark) 1.0 else if (splitAppSlow) 0.5 else 0.6
                        val first = Math.floor(total * share / 0.05 + 1e-9) * 0.05
                        giveBolus(t, first)
                        if (total - first >= 0.05) {
                            appSplits.add(Split(t, total - first, chain.ownSmb.sumOf { it.second }, if (splitAppSlow) 180L else 90L)); nSplit++
                        }
                    } else if (afterHypo) {
                        // CHAIN: after a recent hypo treatment only chainP of the meal part now, the rest on a seen rise.
                        val nowP = minOf(chainP, splitP)
                        val now1 = maxOf(wiz - ml.logged / icM * (1 - nowP), 0.0)
                        giveBolus(t, Math.round(now1 / 0.05) * 0.05)
                        val smbSoFar = chain.ownSmb.sumOf { it.second }
                        splits.add(Split(t, ml.logged / icM * (1 - nowP), smbSoFar, 120L)); nSplit++; nChain++
                    } else if (splitP < 1.0 && ml.logged >= 13.0 && !(splitType && markedFast)) {
                        // Split bolus: part now, the rest of the meal part waits for the rise.
                        val now1 = maxOf(wiz - ml.logged / icM * (1 - splitP), 0.0)
                        giveBolus(t, Math.round(now1 / 0.05) * 0.05)
                        val smbSoFar = chain.ownSmb.sumOf { it.second }
                        splits.add(Split(t, ml.logged / icM * (1 - splitP), smbSoFar, if (splitType) 180L else 90L)); nSplit++
                    } else giveBolus(t, (Math.round(maxOf(wiz, 0.0) / 0.05) * 0.05))
                }
            }
            // Smart calculator (SMARTS): a meal at a low glucose - carbs logged now, the bolus waits. Checks at 10 min,
            // then 15 min, then every minute. Fires when glucose >= 5.5 and rising, or 1.5 mmol/L above the entry.
            // Never while < 4.5 or falling. After 45 min without firing: cancelled (the loop's UAM/SMB covers the meal).
            // The dose is the wizard at the moment of firing: all carbs, minus all IOB (SMB given while waiting included).
            // Split bolus second part (SPLIT_<percent now>): checked from SPLITMIN_<min> (default 45) every minute; given when glucose >= 5.5
            // and not falling, minus the SMB the loop gave since the meal. Dropped after 90 min or if glucose < 4.5.
            if (!sensorGapActive) splits.removeAll { sp ->
                val m = (t - sp.t) / minute
                val rising = readV.size > 5 && t - readT[readT.size - 6] <= 15 * minute && reading >= readV[readV.size - 6]
                val ready = if (splitAbs) devStreak >= 2 && reading >= 90.0 else reading >= 99.0
                if (m > sp.maxMin || (m >= splitMin && reading < 81.0)) { nSplitDrop++; true }
                else if (m >= splitMin && ready && rising) {
                    val rest = sp.u - (chain.ownSmb.sumOf { it.second } - sp.smb0)
                    if (rest >= 0.1) { giveBolus(t, Math.round(rest / 0.05) * 0.05); nSplitGiven++ } else nSplitDrop++
                    true
                } else false
            }
            if (!sensorGapActive) pend?.let { pd ->
                val m = (t - pd.t) / minute
                val check = m == 10L || m >= 15L
                val rising = readV.size > 5 && t - readT[readT.size - 6] <= 15 * minute && reading > readV[readV.size - 6]
                if (m > 45) { pend = null; nCancel++ }
                else if (check && reading >= 81.0 && rising && (reading >= 99.0 || reading >= pd.bg + 27.0)) {
                    var iobAll = basalIob(t)
                    for ((dt, u) in chain.manual + chain.ownSmb) iobAll += u * iobLeft((t - dt) / 60_000.0).first
                    val wiz = pd.g / icAt(pd.t) + (reading - targetP) / isfP - iobAll
                    giveBolus(t, Math.round(maxOf(wiz, 0.0) / 0.05) * 0.05)
                    pend = null; nFired++; delaySum += m
                }
            }
            if (!sensorGapActive && smartL) mealWatch.removeAll { w ->
                w.min = minOf(w.min, reading); w.max = maxOf(w.max, reading)
                val age = (t - w.t) / minute
                if (!w.delayed && age <= 150 && w.min < 70.0) {
                    if (w.bg < smartThr + 27.0) { smartThr = minOf(117.0, smartThr + 4.5); smartUp++ }
                    true
                } else if (w.delayed && age >= 180) {
                    if (w.min >= 70.0 && w.max > 180.0) { smartThr = maxOf(81.0, smartThr - 1.8); smartDown++ }
                    true
                } else age > 180
            }
            // Family: sometimes a manual correction on a rebound after a low.
            if (!sensorGapActive && !corrAsked && t - lastTreat in 10 * minute..120 * minute && reading > 160.0 && readV.size > 6 && t - readT[readT.size - 6] <= 30 * minute && reading > readV[readV.size - 6]) {
                corrAsked = true
                val draw = weightPair?.correctionAt(((t - t0) / minute).toInt()) ?: rnd.nextDouble()
                if (draw * 100 < corrPct) {
                    var iobAll = basalIob(t)
                    for ((dt, u) in chain.manual + chain.ownSmb) iobAll += u * iobLeft((t - dt) / 60_000.0).first
                    val u = Math.round(maxOf((reading - targetP) / isfP - iobAll, 0.0) / 0.05) * 0.05
                    if (u >= 0.1) { giveBolus(t, u); nCorr++ }
                }
            }

            // The loop, every 5 minutes.
            if ((t - t0) % (5 * minute) == 0L) {
                var a = readT.size - 1
                while (a > 0 && t - readT[a - 1] <= 61 * minute) a--
                val winT = LongArray(readT.size - a) { readT[a + it] }
                val winV = (a until readT.size).map { GV(timestamp = readT[it], raw = null, value = readV[it], trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN) }
                val gs = if (sensorGapActive) null else if (ukf == null) glucoseStatus(winV, winT, t) else {
                    // last 6 h, one value per 5 minutes, newest first
                    val n5 = minOf(72, (readT.size - 1) / 5 + 1)
                    val list = MutableList(n5) { j -> InMemoryGlucoseValue(timestamp = readT[readT.size - 1 - 5 * j], value = readV[readT.size - 1 - 5 * j]) }
                    runBlocking { ukf.smooth(list) }
                    val sT = LongArray(n5) { list[n5 - 1 - it].timestamp }
                    val sV = (0 until n5).map { val x = list[n5 - 1 - it]; GV(timestamp = x.timestamp, raw = null, value = x.smoothed ?: x.value, trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN) }
                    glucoseStatus(sV, sT, t)
                }
                // COB the AAPS way: deviation-based absorption, at least min carb impact (4 mg/dL per 5 min).
                val csfP = isfP / icNow
                if (gs != null && lastLoopBg != null) {
                    val dev = (gs.glucose - lastLoopBg!!) + lastAct * isfP * 5
                    lastDev = dev; devStreak = if (dev > 6.0) devStreak + 1 else 0
                    val minRateFallback = dev < 4.0
                    var absorbed = maxOf(dev, 4.0) / csfP
                    for (l in logged) {
                        if (absorbed <= 0) break
                        val x = minOf(l.left, absorbed)
                        l.left -= x
                        absorbed -= x
                        l.absorbedByCob += x
                        if (l.left <= 0.0001 && l.absorbedAt == null) l.absorbedAt = t
                        if (minRateFallback) l.absorbedByMinRate += x
                    }
                }
                // LATE: late meal tail. 90-240 min after a meal of 13 g or more, when absorption is SEEN (deviation > 6 in
                // two cycles), glucose > 7.8 and rising: one small extra bolus per meal = what is above target minus all
                // IOB, times LATEPCT_<p> (default 50 %), at most 30 % of the meal dose. Never under 4.5 or when falling.
                if (lateOn && gs != null && devStreak >= 2 && gs.glucose > 140.0 && gs.delta > 0) {
                    for (ml in mealLog) {
                        val age = (t - ml.first) / minute
                        if (age !in 90L..240L || ml.first in lateDone) continue
                        var iobAll = basalIob(t)
                        for ((dt, u) in chain.manual + chain.ownSmb) iobAll += u * iobLeft((t - dt) / 60_000.0).first
                        // LATECOB: also count the carbs AAPS still sees as not absorbed (COB) - the wizard way.
                        val cobU = if (lateCob) logged.sumOf { it.left } / icNow else 0.0
                        val want = ((gs.glucose - targetP) / isfP + cobU - iobAll) * latePct
                        val u = Math.round(minOf(want, 0.3 * ml.second / icAt(ml.first)) / 0.05) * 0.05
                        lateDone.add(ml.first)
                        if (u >= 0.1) { giveBolus(t, u); nLate++; lateU += u }
                        break
                    }
                }
                // SPLITAPP: the rest of a split meal bolus, decided like the app (see the token above).
                if (splitApp && gs != null) appSplits.removeAll { sp ->
                    val m = (t - sp.t) / minute
                    val rest = Math.floor((sp.u - (chain.ownSmb.sumOf { it.second } - sp.smb0)) / 0.05 + 1e-9) * 0.05
                    val delta15 = gs.shortAvgDelta * 3
                    when {
                        rest < 0.05 -> { nSplitCovered++; true }
                        m > sp.maxMin -> { nSplitDrop++; true }
                        m < 20 || gs.glucose < 81.0 || delta15 < 0.0 -> false
                        gs.glucose >= 99.0 && (delta15 >= 9.0 || lastDev >= 2.0) -> { giveBolus(t, rest); nSplitGiven++; true }
                        else -> false
                    }
                }
                logged.removeAll { t - it.t > 6 * 3_600_000L || it.left <= 0.0 }
                lastLoopBg = gs?.glucose
                val tick = JSONObject().put("t", t)
                    .put("prof", JSONObject().put("basal", profBasal[h]).put("isf", isfP).put("ic", icNow).put("target", if (nightT > 0.0 && (h >= 21 || h < 6)) nightT else targetP).put("peak", peak).put("dia", dia))
                    .put("tt", JSONObject.NULL).put("aaps", JSONObject())
                    .put("cob", logged.sumOf { it.left })
                    .put("carbs3h", logged.filter { t - it.t <= 3 * 3_600_000L }.sumOf { it.g })
                    .put("lastCarb", logged.maxOfOrNull { it.t } ?: 0L)
                // Phone automations and the learner's rebound guard.
                var guardHold = false
                var auditLearnerState = "outside-window"
                var auditAppState = if (rgApp) "outside-window" else "disabled"
                if (gs != null) {
                    if (gs.glucose < 75.6) { smbState = false; smbOffAt = t }
                    else if (gs.glucose > z2On && gs.shortAvgDelta > 1.8) smbState = true
                    else if (!smbState && t - smbOffAt >= 90 * minute) smbState = true
                    val swing = guardChain && treatTimes.count { t - it <= 240 * minute } >= 2
                    val gwEff = if (swing) minOf(240.0, guardW * 1.5) else guardW
                    if (swing && t - lastTreat < gwEff * minute && t - lastTreat >= guardW * minute) nGuardChain++
                    if (gwEff > 0 && t - lastTreat < gwEff * minute) {
                        val meal = logged.any { it.g > 12.0 && it.t >= lastTreat - 30 * minute }
                        val strongRise = gs.glucose > 162.0 && gs.shortAvgDelta > 3.6
                        var release = false
                        if (learnG3) {
                            val unexplained = gs.glucose > treatBg + expRise + relMargin && gs.shortAvgDelta > 1.0
                            val flatHigh = gs.glucose > 180.0 && gs.shortAvgDelta in -1.0..1.0 && t - lastTreat > 45 * minute
                            release = unexplained || flatHigh
                        }
                        auditLearnerState = when { meal -> "meal"; strongRise -> "strong-rise"; release -> "learner-release"; else -> "hold" }
                        if (meal) episodes.lastOrNull()?.meal = true
                        if (!meal && !strongRise && !release) guardHold = true
                        else if (release && !meal && !strongRise) episodes.lastOrNull()?.takeIf { !it.done && !it.released }?.let { it.released = true; releases++ }
                    }
                    if (rgApp && t - lastTreat < rgWin * minute) {
                        val first = treatTimes.filter { t - it < rgWin * minute }.minOrNull() ?: lastTreat
                        val meal = !rgNoMeal && allLogged.any { it.t >= first - 30 * minute && it.t <= t && treatTimes.binarySearch(it.t) < 0 }
                        val early = rgApp2 && ((gs.glucose > 162.0 && gs.shortAvgDelta > 3.6) ||
                            (gs.glucose > treatBg + 80.0 && gs.shortAvgDelta > 1.0) ||
                            (gs.glucose > 180.0 && gs.shortAvgDelta in -1.0..1.0 && t - lastTreat > 45 * minute))
                        auditAppState = when { meal -> "meal"; gs.glucose >= 250.0 -> "high"; early -> "rise"; else -> "hold" }
                        if (meal) nRgMealRelease++
                        else if (gs.glucose >= 250.0) nRgHighRelease++
                        else if (early) nRgRiseRelease++
                        if (!meal && gs.glucose < 250.0 && !early) { guardHold = true; nRgHold++ }
                    }
                }
                val noisy = noiseGuard && readV.size > 16 && t - readT[readT.size - 16] <= 20 * minute && (readV.size - 15 until readV.size).sumOf { Math.abs(readV[it] - 2 * readV[it - 1] + readV[it - 2]) } / 15.0 > noiseThr
                if (noisy) noisyMin += 5
                if (rgApp && guardHold && smbState) nRgSmbEligible++
                val smbOk = smbState && !guardHold && pend == null && !noisy
                for (ep in episodes) {
                    if (ep.done) continue
                    if (sensorGapAffected) ep.sensorGap = true
                    if (!sensorGapActive) {
                        if (reading >= 81.0) ep.rose = true
                        else if (ep.rose && reading < 70.0) ep.newLow = true
                        if (ep.rose && reading < ep.nadir) { ep.nadir = reading; ep.nadirT = t }
                        if (reading > ep.peak) { ep.peak = reading; ep.peakT = t }
                        if (reading > 180.0) ep.highMin += 5
                    }
                    if (t - ep.t0 >= 180 * minute) {
                        ep.done = true
                        if (!ep.sensorGap && learnG2) {
                            val smbEff = effectAt(ep.extra.filter { !it.third }.map { Pair(it.first, it.second) }, ep.nadirT)
                            val tempEff = effectAt(ep.extra.filter { it.third }.map { Pair(it.first, it.second) }, ep.nadirT)
                            val heldEff = effectAt(ep.held, ep.peakT)
                            if (learnG3 && !ep.meal && !ep.newLow && ep.peak > ep.treatBg) expRise = 0.8 * expRise + 0.2 * (ep.peak - ep.treatBg)
                            if (learnG3 && ep.released && ep.newLow && ep.nadir + smbEff + tempEff >= 75.0) relMargin = minOf(120.0, relMargin + 10.0)
                            if (learnG3 && !ep.released && ep.highMin >= 20 && heldEff > 0.0 && ep.peak - heldEff < 180.0) relMargin = maxOf(0.0, relMargin - 5.0)
                            if (ep.newLow && ep.nadir + smbEff + tempEff >= 75.0) {
                                lowsByLoop++
                                if (tempEff > smbEff) capMult = maxOf(1.0, capMult - 0.2) else guardW = minOf(240.0, maxOf(guardW, 60.0) + 20.0)
                                loosenScore = 0; tighten++
                            } else if (ep.newLow) {
                                lowsAnyway++
                            } else if (ep.highMin >= 20 && heldEff > 0.0 && ep.peak - heldEff < 180.0) {
                                overAvoidable++; loosenScore++
                                if (loosenScore >= 3) { guardW = maxOf(0.0, guardW - 10.0); capMult = minOf(2.0, capMult + 0.05); loosenScore = 0; loosen++ }
                            }
                        } else if (!ep.sensorGap && learnG) {
                            if (ep.newLow && (ep.smb > 0.05 || ep.highTemp)) {
                                guardW = minOf(180.0, maxOf(guardW, 60.0) + 20.0)
                                if (ep.highTemp) capMult = maxOf(1.0, capMult - 0.2)
                                overStreak = 0; tighten++
                            } else if (!ep.newLow && ep.highMin >= 20) {
                                overStreak++
                                if (overStreak >= 3) { guardW = maxOf(0.0, guardW - 10.0); capMult = minOf(2.0, capMult + 0.05); overStreak = 0; loosen++ }
                            } else if (!ep.newLow) overStreak = 0
                        }
                    }
                }
                episodes.removeAll { it.done && t - it.t0 > 6 * 3_600_000L }
                val row = JSONObject().put("t", t).put("bgTrue", g).put("smbOk", smbOk).put("guard", guardHold)
                    .put("ntreat", nTreat)
                if (replayTokens.contains("RGSHADOW")) {
                    row.put("auditLearnerGuard", if (gs == null) "unavailable" else auditLearnerState)
                    row.put("auditAppGuard", if (gs == null && rgApp) "unavailable" else auditAppState)
                }
                if (!sensorGapActive) row.put("bg", reading).put("gw", guardW).put("cap", capMult).put("exp", expRise).put("mrg", relMargin).put("cob", logged.sumOf { it.left })
                // Insulin delivery and manual boluses remain reportable during a sensor blackout.
                row.put("man", manThisTick).put("deliv", rateNow)
                row.put("meal", mealThisTick).put("hypo", hypoThisTick).put("prof", profBasal[h]).put("lbg", gs?.glucose ?: JSONObject.NULL)
                if (canEvery > 0) row.put("can", ((t - t0) / 3_600_000.0) % canEvery)
                if (causalFilter || laProtect || stage0) {
                    val canAgeNow = if (canEvery > 0) ((t - t0) / 3_600_000.0) % canEvery else 0.0
                    val afterMeal = mealThisTick > 0.0 || priorEvent(t, 300, "meal")
                    val afterHypo = hypoThisTick > 0.0 || priorEvent(t, 180, "hypo")
                    val afterSmb = priorEvent(t, 180, "units")
                    val afterManual = manThisTick > 0.0 || priorEvent(t, 180, "man")
                    val activityNow = (stAct >= 0 && day >= stAct && (day - stAct) % 7 == 0 && h in 10..23) ||
                        (stAct >= 0 && day > stAct && (day - 1 - stAct) % 7 == 0 && h < 6)
                    val illnessNow = stIll >= 0 && day in stIll until stIll + tok("ILLD", 3.0).toInt()
                    val mealBolusNow = manThisTick > 0.0 && mealThisTick > 0.0
                    val manualCorrectionNow = manThisTick > 0.0 && mealThisTick <= 0.0
                    row.put("afterMeal", afterMeal).put("afterHypo", afterHypo)
                        .put("afterSmb", afterSmb).put("afterManual", afterManual)
                        .put("afterInsulin", afterSmb || afterManual)
                        .put("oldCannula", canAgeNow > 72.0)
                        .put("sensorGap", sensorGapAffected || gs == null)
                        .put("activity", activityNow).put("illness", illnessNow)
                        .put("falseLow", reading < 70.0 && t < compUntil)
                        .put("mealBolus", mealBolusNow).put("manualCorrection", manualCorrectionNow)
                    if (!sensorGapActive && reading < 70.0) {
                        val cause = classifyHypoCause(
                            smbWithin2h = priorEvent(t, 120, "units"),
                            mealBolusWithin3h = priorEvent(t, 180, "mealBolus"),
                            reboundWithin3h = priorEvent(t, 180, "hypo"),
                            afterMeal = afterMeal,
                            afterManual = afterManual,
                            afterSmb = afterSmb,
                            afterHypo = afterHypo,
                        )
                        row.put("hypoCause", cause)
                    }
                }
                manThisTick = 0.0; mealThisTick = 0.0; hypoThisTick = 0.0
                try {
                    if (gs == null) throw IllegalStateException("no glucose")
                    val chained = chainedInputs(chain, tick, t)
                    lastAct = chained.iobArray[0].activity
                    if (replayTokens.contains("RGSHADOW")) {
                        val auditCurve = curve(peak, dia)
                        val auditFrom = t - (dia * 3_600_000).toLong()
                        fun component(entries: List<Pair<Long, Double>>): Double = entries.filter { it.first in auditFrom..t }.sumOf { (dt, u) -> auditCurve((t - dt) / 60_000.0).first * u }
                        val manual = component(chain.manual + chain.extraManual + chain.realBefore)
                        val smb = component(chain.ownSmb)
                        val total = component(chain.doses(t, (dia * 3_600_000).toLong(), until = maxOf(t, chain.activeTemp(t)?.end ?: t)))
                        row.put("auditManualIob", manual).put("auditSmbIob", smb).put("auditNetTempIob", total - manual - smb)
                            .put("auditIobResidual", total - chained.iobArray[0].iob).put("auditActivity", lastAct)
                    }
                    val liveVs = autoIsf321Sens(winV, winT, t, tick, parabolaExperiment.values(winV), parabolaExperiment.minimum)
                    val profileIsf = tick.getJSONObject("prof").getDouble("isf")
                    val actualFactor = profileIsf / liveVs
                    row.put("autoIsfFactor", actualFactor)
                    val rt = runTickAutoIsf(autoIsf, tick, meta, t, chained, gs, smbOk, liveVs = liveVs)
                    if (weightTrace != null) recordWeightTrace(weightTrace, row, tick, rt, liveVs, chained, gs, smbOk,
                        guardHold, noisy, devStreak, t, winV, winT)
                    if (wAttr) {
                        val clamped = actualFactor <= aw.min + 0.0001 || actualFactor >= aw.max - 0.0001
                        val names = listOf("acce", "brake", "pp", "dura", "lower", "higher")
                        val effects = names.map { name ->
                            val without = sensitivityWith(withWeight(aw, name, 0.0), winV, winT, t, tick)
                            val withoutFactor = profileIsf / without
                            name to (Math.abs(actualFactor - withoutFactor) / maxOf(0.0001, Math.abs(withoutFactor)) * 100.0)
                        }
                        val winner = effects.maxByOrNull { it.second }
                        val activeName = if (winner != null && winner.second >= 5.0 && !clamped) winner.first else null
                        val impactPct = if (activeName != null) winner!!.second else 0.0
                        val basalNow = profBasal[h]
                        fun delivered(r: RT): Double {
                            var candidateRate: Double? = if (guardHold && capOn && (r.rate ?: 0.0) > basalNow * capMult) basalNow * capMult else r.rate
                            if (noiseGuard && noisy && (candidateRate ?: 0.0) > basalNow) candidateRate = basalNow
                            var candidateDuration = r.duration
                            if (lateB > 0.0 && !guardHold && devStreak >= 2 && gs.glucose > 140.0 && gs.delta > 0 &&
                                mealLog.any { (t - it.first) / minute in 90L..240L } && r.rate != 0.0) {
                                val floor = minOf(basalNow * lateB, meta.getDouble("maxBasal"))
                                val current = candidateRate ?: (chain.activeTemp(t)?.rate ?: basalNow)
                                if (current < floor) { candidateRate = floor; candidateDuration = 30 }
                            }
                            return (r.units ?: 0.0) + ((candidateRate ?: basalNow) - basalNow) * (candidateDuration ?: 0).toDouble() / 60.0
                        }
                        val actualUnits = delivered(rt)
                        var plusUnits = actualUnits; var minusUnits = actualUnits
                        if (activeName != null) {
                            val currentWeight = weightValue(aw, activeName)
                            val step = weightStep(activeName)
                            val plusWeight = minOf(1.0, currentWeight + step)
                            val minusWeight = maxOf(0.0, currentWeight - step)
                            if (plusWeight != currentWeight) {
                                val plusSens = sensitivityWith(withWeight(aw, activeName, plusWeight), winV, winT, t, tick)
                                plusUnits = delivered(runTickAutoIsf(autoIsf, tick, meta, t, chained, gs, smbOk, liveVs = plusSens))
                            }
                            if (minusWeight != currentWeight) {
                                val minusSens = sensitivityWith(withWeight(aw, activeName, minusWeight), winV, winT, t, tick)
                                minusUnits = delivered(runTickAutoIsf(autoIsf, tick, meta, t, chained, gs, smbOk, liveVs = minusSens))
                            }
                        }
                        wAttrTicks.add(WAttrTick(
                            t, day, activeName, impactPct, clamped, actualUnits, plusUnits, minusUnits, liveVs,
                            row.optBoolean("afterHypo"), row.optBoolean("afterManual"), row.optBoolean("afterMeal"), row.optBoolean("mealBolus"),
                            row.optBoolean("oldCannula"), row.optBoolean("sensorGap"), row.optBoolean("falseLow"), row.optBoolean("illness"),
                            row.optBoolean("activity"), !tick.isNull("tt"), noiseSd > 0.07 || noisy
                        ))
                        val previousBg = lastWAttrBg
                        val lowCross = gs.glucose < 70.2 && (previousBg == null || previousBg >= 70.2)
                        val highCross = gs.glucose > 180.0 && (previousBg == null || previousBg <= 180.0)
                        if (lowCross || highCross) {
                            wAttrCrossings++
                            val missType = if (lowCross) "low" else "high"
                            val fullWindow = wAttrTicks.filter { it.t in (t - 180 * minute) until t }
                            val candidates = wAttrTicks.filter { it.t in (t - 90 * minute)..(t - 30 * minute) && it.weight != null && it.impactPct >= 5.0 && !it.clamped }
                            val targetNow = if (tick.isNull("tt")) tick.getJSONObject("prof").getDouble("target") else tick.getDouble("tt")
                            val missMg = if (lowCross) maxOf(0.0, 70.2 - gs.glucose) else maxOf(0.0, gs.glucose - targetNow)
                            val explained = candidates.mapNotNull { candidate ->
                                val name = candidate.weight!!
                                val clean = fullWindow.size >= 36 && fullWindow.all { x ->
                                    !x.afterHypo && !x.oldCannula && !x.sensorGap && !x.falseLow && !x.illness && !x.activity &&
                                        !x.tempTarget && !x.noisy && (!x.afterManual || (name == "pp" && x.mealBolus))
                                }
                                if (!clean || (name == "pp" && !candidate.afterMeal)) { wAttrBlockedClean++; return@mapNotNull null }
                                if (wAttrOtherProposalTimes.any { it in (t - 7 * 86_400_000L)..t }) { wAttrBlockedOther++; return@mapNotNull null }
                                val plusEffect = if (lowCross) (candidate.actualUnits - candidate.plusUnits) * candidate.isf else (candidate.plusUnits - candidate.actualUnits) * candidate.isf
                                val minusEffect = if (lowCross) (candidate.actualUnits - candidate.minusUnits) * candidate.isf else (candidate.minusUnits - candidate.actualUnits) * candidate.isf
                                val direction = if (plusEffect >= minusEffect) "increase" else "decrease"
                                val effect = maxOf(plusEffect, minusEffect)
                                if (missMg > 0.0 && effect >= missMg * 0.5) Triple(candidate, direction, effect) else null
                            }
                            val best = explained.maxByOrNull { it.third }
                            if (best != null) wAttrEvents.add(WAttrEvent(t, day, best.first.weight!!, best.second, missType, best.third / maxOf(1.0, missMg) * 100.0))
                        }
                        lastWAttrBg = gs.glucose
                    }
                    var smb = rt.units ?: 0.0
                    if (hExp) {
                        val dayNow = ((t - t0) / 86_400_000L).toInt()
                        if (dayNow != hExpDay) {
                            hExpDay = dayNow
                            val from = t - 14 * 86_400_000L
                            val k0 = readT.binarySearch(from).let { if (it >= 0) it else -it - 1 }
                            val n = readV.size - k0
                            val spanDays = if (n > 0) (t - readT[k0]) / 86_400_000.0 else 0.0
                            hExpScale = if (n >= 1500 && spanDays >= 7.0) {
                                val p70 = 100.0 * (k0 until readV.size).count { readV[it] < 70.0 } / n
                                val p54 = 100.0 * (k0 until readV.size).count { readV[it] < 54.0 } / n
                                when {
                                    p70 > 6.0 || p54 > 1.5 -> 0.85
                                    p70 > 4.0 || p54 > 1.0 -> 0.92
                                    else -> 1.0
                                }
                            } else 1.0
                            if (hExpScale < 1.0) hExpDays++
                        }
                        if (smb > 0.0 && hExpScale < 1.0) {
                            val cut = smb - Math.floor(smb * hExpScale / 0.05 + 1e-9) * 0.05
                            smb -= cut; hExpCutU += cut
                        }
                    }
                    if (nightSmbPct >= 0.0 && smb > 0.0 && (h >= 22 || h < 6) && mealLog.none { t - it.first <= 4 * 3_600_000L }) {
                        val cut = smb - Math.floor(smb * nightSmbPct / 100.0 / 0.05 + 1e-9) * 0.05
                        smb -= cut; nightSmbCutU += cut; nightSmbTicks++
                    }
                    if (smb > 0.0) { chain.ownSmb.add(Pair(t, smb)); doses.add(Pair(t, smb)) }
                    val capRate = profBasal[h] * capMult
                    val capApplied = guardHold && capOn && (rt.rate ?: 0.0) > capRate
                    if (rgApp && capApplied) nRgCapApplied++
                    var rate = if (capApplied) capRate else rt.rate
                    if (hExp && hExpScale < 1.0 && (rate ?: 0.0) > profBasal[h]) rate = profBasal[h] + ((rate ?: 0.0) - profBasal[h]) * hExpScale
                    if (noiseGuard && noisy && (rate ?: 0.0) > profBasal[h]) rate = profBasal[h]
                    var dur = rt.duration
                    // LATEB_<x>: in the late meal window (90-240 min after a meal >= 13 g, absorption seen in 2 cycles,
                    // glucose > 7.8 and rising) the temp basal is at least x times the profile basal (max basal respected).
                    // Not when the loop asks for a zero temp, not while the rebound guard holds.
                    if (lateB > 0.0 && !guardHold && devStreak >= 2 && gs.glucose > 140.0 && gs.delta > 0 &&
                        mealLog.any { (t - it.first) / minute in 90L..240L } && rt.rate != 0.0) {
                        val floor = minOf(profBasal[h] * lateB, meta.getDouble("maxBasal"))
                        val cur = rate ?: (chain.activeTemp(t)?.rate ?: profBasal[h])
                        if (cur < floor) { rate = floor; dur = 30; nLateB++ }
                    }
                    episodes.lastOrNull()?.takeIf { !it.done && t - it.t0 <= 150 * minute }?.let { ep ->
                        ep.smb += smb
                        if ((rate ?: 0.0) > profBasal[h] * 1.05 && (dur ?: 0) > 0) ep.highTemp = true
                        if (learnG2) {
                            if (smb > 0.0) ep.extra.add(Triple(t, smb, false))
                            val applied = chain.activeTemp(t)?.rate ?: profBasal[h]
                            if (applied > profBasal[h]) ep.extra.add(Triple(t, (applied - profBasal[h]) * 5 / 60.0, true))
                            if (guardHold) {
                                val want = runTickAutoIsf(autoIsf, tick, meta, t, chained, gs, smbState, liveVs = liveVs)
                                val heldU = maxOf(0.0, (want.units ?: 0.0) - smb) +
                                    maxOf(0.0, (want.rate ?: profBasal[h]) - (rate ?: profBasal[h])) * 5 / 60.0
                                if (heldU > 0.0) ep.held.add(Pair(t, heldU))
                            }
                        }
                    }
                    if (rate != null && dur != null) {
                        chain.activeTemp(t)?.let { it.end = t }
                        if (dur > 0) chain.ownTemps.add(OwnTemp(t, rate, t + dur * minute))
                    }
                    row.put("units", smb).put("rate", rate ?: JSONObject.NULL).put("dur", dur ?: JSONObject.NULL).put("iob", chained.iobArray[0].iob)
                } catch (ex: Throwable) {
                    if (sensorGapActive && ex is IllegalStateException && ex.message == "no glucose") {
                        gapSkipped++
                        row.put("error", "sensor-gap")
                    } else {
                        failed++
                        row.put("error", ex.javaClass.simpleName)
                    }
                }
                out.put(row)
                // LEARNB: the learner's basal card every LBEVERY_<d> days (default 4) at 06:00, accepted at once.
                val lt = Instant.ofEpochMilli(t).atZone(tz)
                if (!learnAll && learnB && lt.hour == 6 && lt.minute == 0 && (if (lbFast) day >= nextBasalDay else day >= lbEvery && day % lbEvery == 0)) {
                    val before = profBasal.sum()
                    learnBasal(day)
                    val d = profBasal.sum() - before
                    basalDirs.add(if (d > 0.05) 1 else if (d < -0.05) -1 else 0)
                    val k = basalDirs.size
                    nextBasalDay = day + (if (lbFast && k >= 2 && basalDirs[k - 1] != 0 && basalDirs[k - 1] == basalDirs[k - 2]) 2 else lbEvery)
                }
                if (!learnAll && pctCard && day >= 17 && day - lastPctDay >= 2 && lt.hour == 6 && lt.minute == 0) pctCardRun(day)
                if (learnCr2 && day >= lbEvery && day % lbEvery == 0 && lt.hour == 6 && lt.minute == 0) learnCrFromMeals(day)
                if (learnCrm && day >= lbEvery && day % lbEvery == 0 && lt.hour == 6 && lt.minute == 0) learnCrBlocks(day)
                if (!learnAll && learnDura && day >= lbEvery && day % lbEvery == 0 && lt.hour == 6 && lt.minute == 0) learnDuraCard(day)
                if (learnAll && lt.hour == 6 && lt.minute == 0) learnAllCheck(day)
                if (out.length() % 500 == 0) clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
            }
            t += minute
        }
        write(outPath, out)
        parabolaExperiment.report(out, t0, days, failed)
        checks.report()
        weightPair?.report(out, t0 + days / 2 * 86_400_000L)
        // RGSHADOW runs only after the completed synthetic replay. It reads rows without mutating them.
        if (replayTokens.contains("RGSHADOW")) {
            val rows = (0 until out.length()).map { out.getJSONObject(it) }
            val events = reboundAuditEvents(rows)
            fun fmt(v: Double) = if (v.isFinite()) String.format(java.util.Locale.US, "%.3f", v) else "unavailable"
            fun bgValue(row: JSONObject, key: String) = fmt(row.optDouble(key, Double.NaN) / 18.0)
            fun flag(row: JSONObject, key: String) = if (row.has(key)) row.optBoolean(key).toString() else "unavailable"
            // Read-only state transitions and IOB accounting checks, not a new guard policy.
            val accounting = rows.filter { it.has("auditIobResidual") }
            println("AIMI audit RGSHADOW accounting: rows=${rows.size} accounted=${accounting.size} missing=${rows.size - accounting.size} max-abs-residual=${accounting.maxOfOrNull { kotlin.math.abs(it.getDouble("auditIobResidual")) } ?: 0.0} report-only")
            for (key in listOf("auditLearnerGuard", "auditAppGuard")) {
                val states = rows.map { it.optString(key, "unavailable") }
                val transitions = rows.indices.drop(1).filter { i -> rows[i].getLong("t") - rows[i - 1].getLong("t") == 5 * minute && states[i] != "unavailable" && states[i - 1] != "unavailable" && states[i] != states[i - 1] }
                val exits = transitions.filter { states[it - 1] == "hold" }
                val starts = transitions.filter { states[it] == "hold" }
                val crossingAfterExit = events.count { ev -> exits.any { i -> i <= ev.crossingIndex && rows[ev.crossingIndex].getLong("t") - rows[i].getLong("t") in 0L..180 * minute } }
                val reasons = exits.groupingBy { states[it] }.eachCount().toSortedMap().entries.joinToString(",") { "${it.key}:${it.value}" }
                println("AIMI audit RGSHADOW transitions: source=$key starts=${starts.size} exits=${exits.size} hold-ticks=${states.count { it == "hold" }} unavailable-ticks=${states.count { it == "unavailable" }} exit-reasons=$reasons crossings-within180-of-exit=$crossingAfterExit report-only")
            }
            // Unified four-part retrospective report. Existing state and delivery are never changed.
            val appStates = rows.map { it.optString("auditAppGuard", "unavailable") }
            val appExits = rows.indices.drop(1).filter { i ->
                appStates[i - 1] == "hold" && appStates[i] !in listOf("hold", "unavailable") &&
                    rows[i].getLong("t") - rows[i - 1].getLong("t") == 5 * minute
            }
            val appStarts = rows.indices.drop(1).filter { i ->
                appStates[i] == "hold" && appStates[i - 1] !in listOf("hold", "unavailable") &&
                    rows[i].getLong("t") - rows[i - 1].getLong("t") == 5 * minute
            }
            // Assign each observed crossing to its most recent observed exit only.
            val assigned = events.mapNotNull { ev ->
                val at = rows[ev.crossingIndex].getLong("t")
                appExits.lastOrNull { i -> i <= ev.crossingIndex && at - rows[i].getLong("t") in 0L..180 * minute }
                    ?.let { it to ev }
            }
            for ((reason, exits) in appExits.groupBy { appStates[it] }.toSortedMap()) {
                val exitRows = exits.map { rows[it] }
                val known = exitRows.filter { it.has("auditIobResidual") }
                val crossings = assigned.filter { it.first in exits }
                val completeFollowup = exits.count { i ->
                    i + 36 < rows.size && (i..i + 36).all { j ->
                        rows[j].getLong("t") - rows[i].getLong("t") == (j - i) * 5 * minute &&
                            !rows[j].has("error") && rows[j].optDouble("bgTrue", Double.NaN).isFinite() &&
                            rows[j].optDouble("bg", Double.NaN).isFinite()
                    }
                }
                println("AIMI audit RGSHADOW RG01-RG02: reason=$reason exits=${exits.size} " +
                    "complete-followup180=$completeFollowup iob-known=${known.size} " +
                    "mean-loop-bg-mmol=${fmt(exitRows.map { it.optDouble("lbg", Double.NaN) / 18.0 }.filter { it.isFinite() }.average())} " +
                    "mean-manual-iob=${fmt(known.map { it.getDouble("auditManualIob") }.average())} " +
                    "mean-smb-iob=${fmt(known.map { it.getDouble("auditSmbIob") }.average())} " +
                    "mean-net-temp-iob=${fmt(known.map { it.getDouble("auditNetTempIob") }.average())} " +
                    "assigned-crossings=${crossings.size} assigned-truth-low=${crossings.count { rows[it.second.crossingIndex].optDouble("bgTrue", Double.NaN) < 70.0 }} report-only")
            }
            // Report the simulator's existing recorded meal/treatment context, not a new classifier.
            val mealRows = rows.count { it.optDouble("meal", 0.0) > 0.0 && it.optDouble("hypo", 0.0) <= 0.0 }
            val treatmentRows = rows.count { it.optDouble("hypo", 0.0) > 0.0 && it.optDouble("meal", 0.0) <= 0.0 }
            val mixedRows = rows.count { it.optDouble("meal", 0.0) > 0.0 && it.optDouble("hypo", 0.0) > 0.0 }
            println("AIMI audit RGSHADOW RG03: meal-only-ticks=$mealRows treatment-only-ticks=$treatmentRows mixed-ticks=$mixedRows " +
                "meal-exits=${appExits.count { appStates[it] == "meal" }} context-only")
            val reactivations = appStarts.count { i ->
                appExits.lastOrNull { it < i }?.let { rows[i].getLong("t") - rows[it].getLong("t") in 1L..180 * minute } ?: false
            }
            println("AIMI audit RGSHADOW RG04: starts=${appStarts.size} exits=${appExits.size} reactivations180=$reactivations " +
                "hold-minutes=${appStates.count { it == "hold" } * 5} assigned-crossings=${assigned.size} " +
                "unassigned-crossings=${events.size - assigned.size} report-only")
            // Count all events before printing a bounded set of examples.
            val truth = events.map { rows[it.crossingIndex].optDouble("bgTrue", Double.NaN) }
            val trueLow = truth.count { it.isFinite() && it < 70.0 }
            val sensorOnly = truth.count { it.isFinite() && it >= 70.0 }
            val missingTruth = truth.count { !it.isFinite() }
            val crossingRows = events.map { rows[it.crossingIndex] }
            val positiveIob = crossingRows.count { it.optDouble("iob", Double.NaN) > 0.0 }
            val missingIob = crossingRows.count { !it.optDouble("iob", Double.NaN).isFinite() }
            val smoothLow = crossingRows.count { it.optDouble("lbg", Double.NaN) < 70.0 }
            val missingSmooth = crossingRows.count { !it.optDouble("lbg", Double.NaN).isFinite() }
            val priorWindows = events.map { event ->
                val at = rows[event.crossingIndex].getLong("t")
                rows.subList(maxOf(0, event.crossingIndex - 12), event.crossingIndex)
                    .filter { at - it.getLong("t") in 1L..60 * minute }
            }
            val priorSmb = priorWindows.count { w -> w.any { it.optDouble("units", 0.0) > 0.0 } }
            val priorManual = priorWindows.count { w -> w.any { it.optDouble("man", 0.0) > 0.0 } }
            val incompleteWindows = priorWindows.count { w ->
                w.size != 12 || w.any { it.has("error") || !it.has("units") || !it.has("man") }
            }
            check(trueLow + sensorOnly + missingTruth == events.size)
            val examples = events.take(8)
            println("AIMI audit RGSHADOW summary: repeat-low-events=${events.size} rows=${rows.size} " +
                "truth-low=$trueLow sensor-only=$sensorOnly truth-missing=$missingTruth " +
                "smooth-low=$smoothLow smooth-missing=$missingSmooth positive-iob=$positiveIob iob-missing=$missingIob " +
                "prior60-smb=$priorSmb prior60-manual=$priorManual incomplete-prior60=$incompleteWindows " +
                "generic-guard-active=${crossingRows.count { it.optBoolean("guard") }} " +
                "examples=${examples.size} omitted-examples=${events.size - examples.size} reconciled=true no-decisions no-dose-writes")
            // Descriptive strata only; neither association nor model truth proves a clinical cause.
            for (kind in listOf("truth-low", "sensor-only", "truth-missing")) {
                val indices = truth.indices.filter { i ->
                    when (kind) {
                        "truth-low" -> truth[i].isFinite() && truth[i] < 70.0
                        "sensor-only" -> truth[i].isFinite() && truth[i] >= 70.0
                        else -> !truth[i].isFinite()
                    }
                }
                val group = indices.map { crossingRows[it] }
                val windows = indices.map { priorWindows[it] }
                val accountedGroup = group.filter { it.has("auditIobResidual") }
                println("AIMI audit RGSHADOW component-stratum: kind=$kind n=${group.size} accounted=${accountedGroup.size} mean-manual-iob=${fmt(accountedGroup.map { it.getDouble("auditManualIob") }.average())} mean-smb-iob=${fmt(accountedGroup.map { it.getDouble("auditSmbIob") }.average())} mean-net-temp-iob=${fmt(accountedGroup.map { it.getDouble("auditNetTempIob") }.average())} mean-activity=${fmt(accountedGroup.map { it.getDouble("auditActivity") }.average())} report-only")
                val knownBasal = group.filter {
                    it.optDouble("deliv", Double.NaN).isFinite() && it.optDouble("prof", Double.NaN).isFinite()
                }
                println("AIMI audit RGSHADOW stratum: kind=$kind n=${group.size} " +
                    "positive-iob=${group.count { it.optDouble("iob", Double.NaN) > 0.0 }} " +
                    "iob-missing=${group.count { !it.optDouble("iob", Double.NaN).isFinite() }} " +
                    "positive-cob=${group.count { it.optDouble("cob", Double.NaN) > 0.0 }} " +
                    "cob-missing=${group.count { !it.optDouble("cob", Double.NaN).isFinite() }} " +
                    "prior60-smb=${windows.count { w -> w.any { it.optDouble("units", 0.0) > 0.0 } }} " +
                    "prior60-manual=${windows.count { w -> w.any { it.optDouble("man", 0.0) > 0.0 } }} " +
                    "basal-above-profile=${knownBasal.count { it.optDouble("deliv") > it.optDouble("prof") }} " +
                    "basal-zero=${knownBasal.count { it.optDouble("deliv") == 0.0 }} " +
                    "basal-missing=${group.size - knownBasal.size} " +
                    "generic-guard-active=${group.count { it.optBoolean("guard") }} " +
                    "guard-missing=${group.count { !it.has("guard") }} " +
                    "after-meal=${group.count { it.optBoolean("afterMeal") }} report-only")
            }
            // Retrospective exposure windows; repeated crossings are not independent episodes.
            // A treatment index is only an episode proxy, not a clinical episode definition.
            for (kind in listOf("truth-low", "sensor-only", "truth-missing")) {
                val selected = events.filterIndexed { i, _ ->
                    when (kind) {
                        "truth-low" -> truth[i].isFinite() && truth[i] < 70.0
                        "sensor-only" -> truth[i].isFinite() && truth[i] >= 70.0
                        else -> !truth[i].isFinite()
                    }
                }
                val treatmentIndices = selected.map { it.treatmentIndex }.distinct()
                println("AIMI audit RGSHADOW episodes: kind=$kind crossings=${selected.size} distinct-treatment-indices=${treatmentIndices.size} proxy-only")
                for (windowMinutes in listOf(30, 60, 120, 180)) {
                    val ticks = windowMinutes / 5
                    val windows = selected.map { event ->
                        val at = rows[event.crossingIndex].getLong("t")
                        rows.subList(maxOf(0, event.crossingIndex - ticks), event.crossingIndex)
                            .filter { at - it.getLong("t") in 1L..windowMinutes * minute }
                    }
                    val complete = windows.filter { w ->
                        w.size == ticks && w.zipWithNext().all { (a, b) -> b.getLong("t") - a.getLong("t") == 5 * minute } &&
                            w.all { !it.has("error") && !it.optBoolean("sensorGap") &&
                                listOf("units", "man", "deliv", "prof").all { key -> it.optDouble(key, Double.NaN).isFinite() } }
                    }
                    println("AIMI audit RGSHADOW window: kind=$kind minutes=$windowMinutes n=${selected.size} " +
                        "complete=${complete.size} incomplete=${selected.size - complete.size} " +
                        "any-smb=${complete.count { w -> w.any { it.optDouble("units") > 0.0 } }} " +
                        "any-manual=${complete.count { w -> w.any { it.optDouble("man") > 0.0 } }} " +
                        "any-basal-above-profile=${complete.count { w -> w.any { it.optDouble("deliv") > it.optDouble("prof") } }} " +
                        "any-zero-basal=${complete.count { w -> w.any { it.optDouble("deliv") == 0.0 } }} report-only")
                }
            }
            examples.forEach { event ->
                val row = rows[event.crossingIndex]
                val treat = rows[event.treatmentIndex]
                val at = row.getLong("t")
                val prev = rows[event.crossingIndex - 1]
                val prior = rows.subList(maxOf(0, event.crossingIndex - 36), event.crossingIndex)
                    .filter { at - it.getLong("t") in 1L..180 * minute }
                val last60 = prior.filter { at - it.getLong("t") <= 60 * minute }
                val lastRelease = prior.zipWithNext().lastOrNull { (a, b) ->
                    a.optBoolean("guard") && !b.optBoolean("guard")
                }?.second
                val releaseAge = lastRelease?.let { ((at - it.getLong("t")) / minute).toString() } ?: "not-observed"
                val local = Instant.ofEpochMilli(at).atZone(tz)
                println(
                    "AIMI audit RGSHADOW event: day=${rowDay(row) + 1} time=${"%02d:%02d".format(local.hour, local.minute)} " +
                        "since-treatment-min=${(at - treat.getLong("t")) / minute} treatment-g=${fmt(treat.optDouble("hypo", Double.NaN))} " +
                        "bg-mmol=${bgValue(row, "bg")} true-bg-mmol=${bgValue(row, "bgTrue")} smooth-bg-mmol=${bgValue(row, "lbg")} " +
                        "delta5-mmol=${fmt((row.optDouble("bg", Double.NaN) - prev.optDouble("bg", Double.NaN)) / 18.0)} " +
                        "smooth-delta5-mmol=${fmt((row.optDouble("lbg", Double.NaN) - prev.optDouble("lbg", Double.NaN)) / 18.0)} " +
                        "iob-u=${fmt(row.optDouble("iob", Double.NaN))} cob-g=${fmt(row.optDouble("cob", Double.NaN))} " +
                        "smb-prior60-u=${fmt(last60.sumOf { it.optDouble("units", 0.0) })} manual-prior60-u=${fmt(last60.sumOf { it.optDouble("man", 0.0) })} " +
                        "delivered-basal-rate-u-h=${fmt(row.optDouble("deliv", Double.NaN))} profile-basal-u-h=${fmt(row.optDouble("prof", Double.NaN))} " +
                        "guard=${flag(row, "guard")} last-observed-release-age-min=$releaseAge " +
                        "false-low-flag=${flag(row, "falseLow")} after-meal=${flag(row, "afterMeal")} " +
                        "autoisf-factor=${fmt(row.optDouble("autoIsfFactor", Double.NaN))} " +
                        "insulin-activity=unavailable deviations=unavailable release-reason=unavailable report-only"
                )
            }
            // Complete aggregate above; examples are intentionally limited.
        }
        // SHAPEAUDIT is opt-in and report-only; it measures the same sensor BG series used by compare_days.py.
        if (shapeAudit) {
            val samples = ArrayList<Pair<Int, Double>>()
            for (i in 0 until out.length()) {
                val row = out.getJSONObject(i)
                if (row.has("bg") && !row.isNull("bg")) {
                    val bg = row.optDouble("bg", Double.NaN)
                    if (bg.isFinite()) samples.add(Pair(hourOf(row.getLong("t")), bg))
                }
            }
            val shape = normalizedHourlyShape(samples)
            val meanMae = shape.meanRatio.indices.map { Math.abs(shape.meanRatio[it] - anonymizedMeanShape[it]) }.average()
            val sdMae = shape.sdRatio.indices.map { Math.abs(shape.sdRatio[it] - anonymizedSdShape[it]) }.average()
            fun ratios(values: DoubleArray) = values.joinToString(prefix = "[", postfix = "]") {
                java.lang.String.format(java.util.Locale.US, "%.3f", it)
            }
            println(
                "AIMI audit SHAPEAUDIT: valid-samples=" + samples.size +
                    " mean-ratio-MAE=" + java.lang.String.format(java.util.Locale.US, "%.4f", meanMae) +
                    " sd-ratio-MAE=" + java.lang.String.format(java.util.Locale.US, "%.4f", sdMae) +
                    " reference=anonymized-v1 report-only"
            )
            println("AIMI audit SHAPEAUDIT mean-ratio-by-hour=" + ratios(shape.meanRatio))
            println("AIMI audit SHAPEAUDIT sd-ratio-by-hour=" + ratios(shape.sdRatio))
        }
        // WATTR is report-only. Emit its accumulated evidence so planted-cause runs can be scored.
        if (wAttr) {
            val cards = listOf("acce", "brake", "pp", "dura", "lower", "higher")
            val cardCounts = cards.joinToString(",") { card ->
                val events = wAttrEvents.filter { it.weight == card }
                "$card:${events.size}(increase=${events.count { it.direction == "increase" }},decrease=${events.count { it.direction == "decrease" }})"
            }
            println("AIMI audit WATTR: crossings=$wAttrCrossings events=${wAttrEvents.size} blocked-clean=$wAttrBlockedClean blocked-other=$wAttrBlockedOther cards=$cardCounts")
            if (lexpl) lexplCardReports.add(
                "weights passed=${if (wAttrEvents.isNotEmpty()) "clean-window,active-effect>=5%,not-clamped,counterfactual>=50%,no-other-card-pending" else "none"} " +
                    "events=${wAttrEvents.size} blocked-clean=$wAttrBlockedClean blocked-other=$wAttrBlockedOther " +
                    "repeat-days=not-evaluated-in-WATTR"
            )
            wAttrEvents.forEach { event ->
                println("AIMI audit WATTR event: day=${event.day} card=${event.weight} direction=${event.direction} miss=${event.miss} explained_pct=${"%.1f".format(event.explainedPct)}")
            }
        }
        // LSTAGE0 is a report-only data-quality audit. It does not gate or alter replay behaviour.
        if (stage0) {
            val rows = (0 until out.length()).map { out.getJSONObject(it) }
            fun dayOf(ts: Long) = ((ts - t0) / 86_400_000L).toInt()
            fun affectedDays(flag: (JSONObject) -> Boolean) =
                rows.filter(flag).map { dayOf(it.getLong("t")) }.toSet()
            fun mealCount(days: Set<Int>) = meals.count { it.logged > 12.0 && dayOf(it.t) in days }
            val cannulaDays = affectedDays { it.optBoolean("oldCannula") }
            val sensorDays = affectedDays { it.optBoolean("sensorGap") || it.optBoolean("falseLow") }
            val illnessDays = affectedDays { it.optBoolean("illness") }
            val activityDays = affectedDays { it.optBoolean("activity") }
            val minRateMeals = allLogged.filter { it.g > 12.0 && it.absorbedByCob > 0.0 &&
                it.absorbedByMinRate / it.absorbedByCob >= 0.5 }
            val minRateDays = minRateMeals.map { dayOf(it.t) }.toSet()
            val untreatedLowRows = rows.indices.filter { i ->
                val r = rows[i]
                val bg = r.optDouble("bg", Double.NaN)
                if (!bg.isFinite() || bg >= 70.0) false
                else {
                    val previous = if (i > 0) rows[i - 1].optDouble("bg", Double.NaN) else Double.NaN
                    val crossing = !previous.isFinite() || previous >= 70.0
                    crossing && (i..minOf(rows.lastIndex, i + 3)).none { j ->
                        rows[j].optDouble("hypo", 0.0) > 0.0
                    }
                }
            }
            val untreatedHypoDays = untreatedLowRows.map { dayOf(rows[it].getLong("t")) }.toSet()
            println("AIMI audit LSTAGE0: cannula-age>72h days=${cannulaDays.size} meals=${mealCount(cannulaDays)}; " +
                "sensor-gap/false-low days=${sensorDays.size} meals=${mealCount(sensorDays)}; " +
                "illness days=${illnessDays.size} meals=${mealCount(illnessDays)}; " +
                "activity days=${activityDays.size} meals=${mealCount(activityDays)}; " +
                "COB-min-rate meals=${minRateMeals.size} days=${minRateDays.size}; " +
                "low-without-hypo-carbs-in-next-15m episodes=${untreatedLowRows.size} days=${untreatedHypoDays.size}; " +
                "calibration-window=UNAVAILABLE(no calibration-event field); " +
                "medical-procedure=UNAVAILABLE(no procedure field); report-only")
            if (lexpl) lexplCardReports.add(
                "stage0 passed=day/meal audit; blocked-or-unavailable=calibration-window,medical-procedure " +
                    "cannulaDays=${cannulaDays.size} sensorDays=${sensorDays.size} illnessDays=${illnessDays.size} " +
                    "activityDays=${activityDays.size} minRateMeals=${minRateMeals.size} untreatedLows=${untreatedLowRows.size}"
            )
        }
        // LISF2 is a report-only BerNie-sign ISF card. It never changes isfP or insulin delivery.
        // Autotune categorization is restricted to windows where the recorded AutoISF factor stayed at 1.0.
        if (lisf2) {
            val rows = (0 until out.length()).map { out.getJSONObject(it) }
            fun num(r: JSONObject, key: String) = r.optDouble(key, 0.0).let { if (it.isFinite()) it else 0.0 }
            val n = rows.size
            val insulin = DoubleArray(n) { i ->
                val r = rows[i]
                val next = rows.getOrNull(i + 1) ?: r
                num(next, "deliv") * 5.0 / 60.0 + num(r, "units") + num(r, "man")
            }
            val activity = DoubleArray(n) { k ->
                var total = 0.0
                for (j in 0..minOf(60, k)) total += insulin[k - j] * kern5[j]
                total
            }
            val names = listOf("morning", "day", "evening", "night")
            val samples = names.associateWith { ArrayList<Pair<Int, Double>>() }
            val rejects = names.associateWith { linkedMapOf<String, Int>() }
            val candidates = names.associateWith { intArrayOf(0) }
            var k = 72
            while (k < n - 36) {
                val r = rows[k]
                val bg = r.optDouble("bg", Double.NaN)
                val isCorrection = (num(r, "units") > 0.0 || r.optBoolean("manualCorrection")) &&
                    bg.isFinite() && bg > 180.0
                if (!isCorrection) { k++; continue }
                val hour = hourOf(r.getLong("t"))
                val block = when (hour) {
                    in 5..10 -> "morning"
                    in 11..16 -> "day"
                    in 17..21 -> "evening"
                    else -> "night"
                }
                candidates.getValue(block)[0]++
                val window = (k - 72)..(k + 36)
                val windowRows = window.map { rows[it] }
                val rejection = when {
                    windowRows.any { !it.has("bg") || !it.optDouble("bg", Double.NaN).isFinite() } -> "missing-bg"
                    windowRows.any { it.optBoolean("sensorGap") || it.optBoolean("falseLow") } -> "sensor"
                    windowRows.any { it.optBoolean("oldCannula") } -> "cannula"
                    windowRows.any { it.optBoolean("illness") || it.optBoolean("activity") } -> "illness-activity"
                    windowRows.any { num(it, "meal") > 0.0 || num(it, "hypo") > 0.0 } -> "meal-hypo"
                    windowRows.any { it.optBoolean("manualCorrection") && it !== r } -> "overlapping-manual"
                    windowRows.any { kotlin.math.abs(num(it, "autoIsfFactor") - 1.0) > 0.01 } -> "autoisf-not-1"
                    block == "night" && num(r, "iob") < 0.30 -> "night-iob<0.30"
                    else -> null
                }
                if (rejection != null) {
                    val counts = rejects.getValue(block)
                    counts[rejection] = (counts[rejection] ?: 0) + 1
                    k++
                    continue
                }
                var netActivity = 0.0
                for (j in k until k + 36) netActivity += activity[j] - num(rows[j], "prof") / 12.0
                if (netActivity < 0.30) {
                    val counts = rejects.getValue(block)
                    counts["insufficient-net-iob"] = (counts["insufficient-net-iob"] ?: 0) + 1
                    k++
                    continue
                }
                val endBg = rows[k + 36].optDouble("bg", Double.NaN)
                val estimate = (bg - endBg) / netActivity
                if (!estimate.isFinite() || estimate <= 0.0) {
                    val counts = rejects.getValue(block)
                    counts["no-positive-response"] = (counts["no-positive-response"] ?: 0) + 1
                    k++
                    continue
                }
                samples.getValue(block).add(Pair(rowDay(r), estimate))
                k += 36
            }
            for (block in names) {
                val accepted = samples.getValue(block)
                val dayCount = accepted.map { it.first }.distinct().size
                val values = accepted.map { it.second }.sorted()
                val median = if (values.isEmpty()) Double.NaN else values[values.size / 2]
                val gate = values.size >= 5 && dayCount >= 3
                val direction = when {
                    !gate -> "silent"
                    median > isfStart * 1.10 -> "ISF+"
                    median < isfStart * 0.90 -> "ISF-"
                    else -> "silent"
                }
                val proposed = when (direction) {
                    "ISF+" -> isfStart * 1.10
                    "ISF-" -> isfStart / 1.10
                    else -> isfStart
                }
                println("AIMI audit LISF2: block=$block candidates=${candidates.getValue(block)[0]} accepted=${values.size} rejected=${candidates.getValue(block)[0] - values.size} days=$dayCount median=${if (median.isFinite()) "%.1f".format(median) else "-"} profile=${"%.1f".format(isfStart)} proposal=$direction proposed=${"%.1f".format(proposed)} step=10% gate=${if (gate) "PASS" else "FAIL"} rejects=${rejects.getValue(block).entries.joinToString(",") { "${it.key}:${it.value}" }} night-IOB-gate=0.30 report-only")
                if (lexpl) {
                    val blocked = ArrayList<String>()
                    if (values.size < 5) blocked.add("accepted<5")
                    if (dayCount < 3) blocked.add("distinct-days<3")
                    rejects.getValue(block).forEach { (reason, count) -> blocked.add("$reason:$count") }
                    lexplCardReports.add(
                        "ISF/$block passed=${if (values.isNotEmpty()) "window+net-iob" else "none"} " +
                            "blocked=${blocked.ifEmpty { listOf("no-blocker") }.joinToString("+")}"
                    )
                }
            }
        }
        // LCR3 is report-only. Match the established CR audit's causal exclusions before judging post-meal direction.
        // It never changes icNow, icP, profile values or insulin delivery.
        if (lcr3) {
            val allRows = (0 until out.length()).map { out.getJSONObject(it) }
            val rows = allRows.filter { it.has("bg") && it.optDouble("bg", Double.NaN).isFinite() }
            val endTime = allRows.lastOrNull()?.getLong("t") ?: t0
            val candidates = meals.filter { it.logged >= 13.0 && it.t <= endTime - 360 * minute }
            val rejected = linkedMapOf<String, Int>()
            fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
            var accepted = 0
            var lowMeals = 0
            var highAfterAbsorption = 0
            var highResolvedAfterAbsorption = 0
            val acceptedDays = HashSet<Int>()
            for (meal in candidates) {
                val tm = meal.t
                if (meal.logged > 60.0) { reject("over-60g"); continue }
                val provenance = allLogged.firstOrNull { it.t == tm && kotlin.math.abs(it.g - meal.logged) < 0.01 }
                if (provenance == null) { reject("missing-absorption-provenance"); continue }
                if (provenance.absorbedByCob <= 0.0 ||
                    provenance.absorbedByMinRate / provenance.absorbedByCob >= 0.5) {
                    reject("cob-min-rate"); continue
                }
                val absorbedAt = provenance.absorbedAt
                if (absorbedAt == null || absorbedAt > tm + 360 * minute) { reject("not-fully-absorbed"); continue }

                val allWindow = allRows.filter { it.getLong("t") in tm..(tm + 360 * minute) }
                val window = rows.filter { it.getLong("t") in tm..(tm + 360 * minute) }
                if (allWindow.size < 72 || window.size < 72 || allWindow.any { !it.has("bg") }) {
                    reject("incomplete-bg-window"); continue
                }
                if (hasSensorGap(allWindow) || allWindow.any { it.optBoolean("falseLow") }) {
                    reject("sensor-fault"); continue
                }
                if (allWindow.any { it.optBoolean("oldCannula") || it.optBoolean("illness") || it.optBoolean("activity") }) {
                    reject("cannula-illness-activity"); continue
                }

                val priorWindow = allRows.filter { it.getLong("t") in (tm - 120 * minute) until tm }
                if (priorWindow.any {
                        hasRecentHypoEvidence(it.optDouble("bg", Double.NaN), it.optDouble("hypo", 0.0))
                    }) {
                    reject("prior-hypo-rebound"); continue
                }
                val priorSmb = priorWindow.any { it.optDouble("units", 0.0) > 0.0 }
                val priorManual = priorWindow.any { it.optDouble("man", 0.0) > 0.0 }
                if (priorSmb || priorManual) {
                    reject(when {
                        priorSmb && priorManual -> "prior-smb+manual"
                        priorSmb -> "prior-smb"
                        else -> "prior-manual"
                    }); continue
                }
                if (allWindow.any { it.optDouble("units", 0.0) > 0.0 }) {
                    reject("smb-within-6h"); continue
                }
                if (allWindow.any { it.optBoolean("manualCorrection") }) {
                    reject("manual-correction-within-6h"); continue
                }
                val mealTick = allRows.firstOrNull { it.getLong("t") == tm }
                if (mealTick?.optBoolean("mealBolus") != true) {
                    reject("missing-meal-bolus"); continue
                }

                val early = window.filter { it.getLong("t") <= tm + 240 * minute }
                val lowRows = early.filter { it.getDouble("bg") < 70.2 }
                if (lowRows.any { it.optString("hypoCause") != "meal_bolus" }) {
                    reject("ambiguous-low-cause"); continue
                }
                val preAbsorptionHigh = window.any {
                    it.getLong("t") < absorbedAt && it.getDouble("bg") > 180.0
                }
                val afterAbsorption = window.filter { it.getLong("t") >= absorbedAt }
                if (afterAbsorption.isEmpty()) { reject("no-post-absorption-data"); continue }
                val persistentHigh = afterAbsorption.any { it.getDouble("bg") > 180.0 }

                accepted++
                acceptedDays.add(rowDay(allWindow.first()))
                if (lowRows.isNotEmpty()) lowMeals++
                else if (persistentHigh) highAfterAbsorption++
                else if (preAbsorptionHigh) highResolvedAfterAbsorption++
            }
            val lowRate = if (accepted == 0) 0.0 else lowMeals.toDouble() / accepted
            val highRate = if (accepted == 0) 0.0 else highAfterAbsorption.toDouble() / accepted
            val gate = accepted >= 5 && acceptedDays.size >= 3
            val direction = when {
                !gate -> "silent"
                lowRate >= 0.30 -> "CR+"
                highRate >= 0.40 && lowRate <= 0.10 -> "CR-"
                else -> "silent"
            }
            val rejectedCount = rejected.values.sum()
            assertAuditReconciles("LCR3", candidates.size, accepted, rejectedCount)
            println("AIMI audit LCR3: candidates=${candidates.size} accepted=$accepted rejected=$rejectedCount " +
                "days=${acceptedDays.size} low-meals=$lowMeals low-rate=${"%.2f".format(lowRate)} " +
                "high-after-absorption=$highAfterAbsorption high-rate=${"%.2f".format(highRate)} " +
                "high-resolved-after-absorption=$highResolvedAfterAbsorption " +
                "proposal=$direction gate=${if (gate) "PASS" else "FAIL"} " +
                "rejects=${rejected.entries.joinToString(",") { "${it.key}:${it.value}" }} " +
                "max-meal=60g COB-zero-within-6h COB-min-rate-exclusion=50% causal-exclusions=CRAUDIT report-only")
            if (lexpl) {
                val blocked = ArrayList<String>()
                if (accepted < 5) blocked.add("accepted<5")
                if (acceptedDays.size < 3) blocked.add("distinct-days<3")
                rejected.forEach { (reason, count) -> blocked.add("$reason:$count") }
                lexplCardReports.add(
                    "CR passed=${if (candidates.isNotEmpty()) "logged-meal>=13g,6h-followup" else "none"} " +
                        "blocked=${blocked.ifEmpty { listOf("no-blocker") }.joinToString("+")}"
                )
            }
        }
        // LEXPL is report-only: it explains the completed replay and never changes learner or insulin state.
        if (lexpl) {
            val rows = (0 until out.length()).map { out.getJSONObject(it) }
            val mealTimes = meals.map { it.t }.toSet()
            val minRateMealTimes = allLogged.filter { meal ->
                meal.t in mealTimes && meal.g >= 13.0 && meal.absorbedByCob > 0.0 &&
                    meal.absorbedByMinRate / meal.absorbedByCob >= 0.5
            }.map { it.t }.toSet()
            var lowEpisodes = 0
            var i = 0
            while (i < rows.size) {
                val row = rows[i]
                val bg = row.optDouble("bg", Double.NaN)
                val previous = if (i > 0) rows[i - 1].optDouble("bg", Double.NaN) else Double.NaN
                val lowCross = bg.isFinite() && bg < 70.0 && (!previous.isFinite() || previous >= 70.0)
                if (!lowCross) { i++; continue }
                var end = i
                while (end + 1 < rows.size) {
                    val nextBg = rows[end + 1].optDouble("bg", Double.NaN)
                    if (!nextBg.isFinite() || nextBg >= 70.0) break
                    end++
                }
                val startTime = row.getLong("t")
                val minRateMealTime = minRateMealTimes.filter { it <= startTime && startTime - it <= 360 * minute }.maxOrNull()
                val minRateMeal = minRateMealTime != null
                val nadir = (i..end).minOf { rows[it].optDouble("bg", Double.NaN) }
                val local = Instant.ofEpochMilli(startTime).atZone(tz)
                val cause = explainLowCause(row, minRateMeal)
                println(
                    "AIMI audit LEXPL low: day=${rowDay(row) + 1} time=${"%02d:%02d".format(local.hour, local.minute)} " +
                        "bg=${"%.1f".format(bg)} nadir=${"%.1f".format(nadir)} cause=$cause " +
                        "evidence=${explainLowEvidence(row, minRateMeal)}"
                )
                lowEpisodes++
                i = end + 1
            }
            if (lb2 || lb3 || lb5) {
                hourNeeds(minOf(out.length(), lbDays * 288), audit = true)
                lexplCardReports.add("basal $lexplBasalSummary")
            } else lexplCardReports.add("basal blocked=basal-learner-token-not-enabled")
            if (pctCard) lexplCardReports.add(
                "PCT up=$pctUp down=$pctDown final=${"%.0f".format(pctNow * 100)}% " +
                    "rules=down-low>4% (or >6%/2 checks); up-high>8%,low<=3%,TDD-rise>=15% or high>12%,PCTSTRICT"
            )
            if (learnDura) lexplCardReports.add(
                "DURA final=${"%.2f".format(aw.dura)} rules=5-valid-days,flat-high>=2%,low<=3% for increase; low>4% for decrease"
            )
            lexplCardReports.forEach { println("AIMI audit LEXPL card: $it") }
            println("AIMI audit LEXPL summary: low-episodes=$lowEpisodes cards=${lexplCardReports.size} report-only; no learner or insulin writes")
        }
        // DUMPCSV is report-only and OFF by default. Replay rows are already 5-minute ticks.
        // Export exactly one CSV row per tick; deliv is the basal rate for the following 5-minute interval.
        if (prefsText.split(Regex("[,\\s]+")).contains("DUMPCSV")) {
            val localMidnight = Instant.ofEpochMilli(t0).atZone(tz).toLocalDate().atStartOfDay(tz).toInstant().toEpochMilli()
            println("AIMI_DUMPCSV_BEGIN")
            println("time_min,bg_true_mgdl,bg_sensor_mgdl,insulin_u,carbs_g,hypo_treat_g")
            var insulinTotal = 0.0
            for (i in 0 until out.length()) {
                val r = out.getJSONObject(i)
                val next = if (i + 1 < out.length()) out.getJSONObject(i + 1) else r
                val insulinU = next.optDouble("deliv", 0.0) * 5.0 / 60.0 +
                    r.optDouble("units", 0.0) + r.optDouble("man", 0.0)
                insulinTotal += insulinU
                val timeMin = (r.getLong("t") - localMidnight) / minute
                val trueBg = if (r.has("bgTrue")) r.optDouble("bgTrue", Double.NaN).takeIf { it.isFinite() }?.toString() ?: "" else ""
                val sensorBg = if (r.has("bg")) r.optDouble("bg", Double.NaN).takeIf { it.isFinite() }?.toString() ?: "" else ""
                println("$timeMin,$trueBg,$sensorBg,$insulinU,${r.optDouble("meal", 0.0)},${r.optDouble("hypo", 0.0)}")
            }
            val daysFromRows = out.length() / 288.0
            println("AIMI_DUMPCSV_END")
            println("AIMI_DUMPCSV_CHECK rows=${out.length()} step_min=5 insulin_total_u=${"%.4f".format(insulinTotal)} days=${"%.4f".format(daysFromRows)} insulin_u_day=${"%.4f".format(insulinTotal / daysFromRows)}")
        }
        if (crAudit) {
            println("AIMI audit CRAUDIT: counting-only; no CR/ISF parameter writes")
            isfSeen()
            crBlockVerdict()
        }
        println("AIMI replay: synthetic $days days, $nMeals meals, $nTreat hypo treatments, $nCorr rebound corrections, $failed failed ticks, smart: $nDelayed delayed, $nFired fired (avg ${if (nFired > 0) delaySum / nFired else 0} min), $nCancel cancelled, unlogged meals $nUnlog, late tail $nLate boluses ${"%.1f".format(lateU)} U, late basal floor $nLateB ticks, treatments avg ${if (nTreat > 0) "%.1f".format(treatSum / nTreat) else "-"} g, split: $nSplit, second part given $nSplitGiven, dropped $nSplitDrop")
        if (mealAudit) {
            fun lowAfter(m: MealMark): Boolean {
                var i = readT.binarySearch(m.t + 15 * minute).let { if (it < 0) -it - 1 else it }
                while (i < readT.size && readT[i] <= m.t + 240 * minute) { if (readV[i] < 70.0) return true; i++ }
                return false
            }
            fun line(name: String, l: List<MealMark>) = "$name n=${l.size} low4h=${l.count { lowAfter(it) }} (${if (l.isEmpty()) 0 else 100 * l.count { lowAfter(it) } / l.size}%)"
            println("AIMI audit MEALS: " + listOf(line("afterHypo", mealMarks.filter { it.afterHypo }), line("falling", mealMarks.filter { it.falling }),
                line("afterHypoFalling", mealMarks.filter { it.afterHypo && it.falling }), line("other", mealMarks.filter { !it.afterHypo && !it.falling })).joinToString("; ") + " report-only")
        }
        if (hExp) println("AIMI replay: HEXP days with less insulin $hExpDays, SMB cut ${"%.2f".format(hExpCutU)} U")
        if (nightSmbPct >= 0.0) println("AIMI replay: NIGHTSMB_${nightSmbPct.toInt()} night SMB cut on $nightSmbTicks loop runs, ${"%.2f".format(nightSmbCutU)} U")
        if (rgApp) println("AIMI audit REBOUND: hypoTreatments=$nTreat window=${rgWin}m cap=${"%.2f".format(capMult)}x holdCycles=$nRgHold smbEligibleCyclesHeld=$nRgSmbEligible basalCapsApplied=$nRgCapApplied releases=meal:$nRgMealRelease,high:$nRgHighRelease,rise:$nRgRiseRelease report-only")
        if (splitApp) println("AIMI replay: app rules: app split $nSplit, rest given $nSplitGiven, covered by SMB $nSplitCovered, dropped $nSplitDrop")
        if (smartS || smartL) println("AIMI audit SMARTS: delayed=$nDelayed fired=$nFired cancelled=$nCancel pending=${if (pend == null) 0 else 1} avgDelayMin=${if (nFired > 0) delaySum / nFired else 0} SMARTL=$smartL threshold=${"%.1f".format(smartThr / 18.0)} up=$smartUp down=$smartDown report-only")
        if (splitApp) println("AIMI audit SPLITAPP: slow=$splitAppSlow splitParts=$nSplit restGiven=$nSplitGiven coveredBySMB=$nSplitCovered dropped=$nSplitDrop remaining=${appSplits.size} report-only")
        if (learnG3) println("AIMI replay: learner 3 let SMB go early $releases times; expected rebound ${expRise.roundToInt()} mg/dL, margin ${relMargin.roundToInt()} mg/dL")
        if (learnG2) println("AIMI replay: learner 2 saw $lowsByLoop lows caused by the loop, $lowsAnyway lows that would come anyway, $overAvoidable overshoots the guard caused")
        if (noiseGuard) println("AIMI replay: NOISEGUARD noisy ${noisyMin / 60} h")
        if (learnAll) println("AIMI replay: learner ALL cards $laCount, ISF ${"%.0f".format(isfStart)} -> ${"%.0f".format(isfP)}, CR blocks ${crBlock.joinToString("/") { "%.2f".format(it) }}, dura ${"%.2f".format(aw.dura)}, pct ${"%.0f".format(pctNow * 100)}")
        if (pctCard || lbFast) println("AIMI replay: PCT ended ${"%.0f".format(pctNow * 100)} % (up $pctUp down $pctDown), basal cards ${basalDirs.size} dirs $basalDirs")
        if (chainP > 0.0 || smartL || guardChain || learnCrm)
            println("AIMI replay: CHAIN meals $nChain, SMARTL level ${"%.1f".format(smartThr / 18.0)} (up $smartUp down $smartDown), GUARDCHAIN minutes $nGuardChain, CR blocks ${crBlock.joinToString { "%.2f".format(it) }}")
        if (learnG) println("AIMI replay: learner ended with guard ${guardW.roundToInt()} min, cap ${"%.2f".format(capMult)}x profile; stricter $tighten times, looser $loosen times")
        println("AIMI replay: ${out.length()} ticks, $failed failed, $gapSkipped sensor-gap ticks intentionally skipped")
    }

    private fun readHistory(data: JSONObject): History {
        val icfg = ICfg(insulinLabel = "replay", peak = 45, dia = 5.0, concentration = 1.0)
        val bg = data.getJSONArray("bg").rows().mapTo(mutableListOf()) {
            GV(timestamp = it.getLong(0), raw = null, value = it.getDouble(1), trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
        }
        val boluses = data.getJSONArray("boluses").rows().mapTo(mutableListOf()) {
            BS(timestamp = it.getLong(0), amount = it.getDouble(1), type = if (it.getBoolean(2)) BS.Type.SMB else BS.Type.NORMAL, iCfg = icfg)
        }
        val carbs = data.getJSONArray("carbs").rows().mapTo(mutableListOf()) { CA(timestamp = it.getLong(0), duration = 0L, amount = it.getDouble(1)) }
        val temps = data.getJSONArray("temps").rows().mapTo(mutableListOf()) {
            TB(timestamp = it.getLong(0), type = TB.Type.NORMAL, isAbsolute = true, rate = it.getDouble(1), duration = it.getLong(2))
        }
        return History(bg, boluses, carbs, temps)
    }

    private fun JSONArray.rows(): List<JSONArray> = (0 until length()).map { getJSONArray(it) }

    /** The database as AAPS had it at the tick: nothing after `now()`. */
    private fun stubDatabase(harness: DetermineBasalAimiScenarioTestHarness, h: History, now: () -> Long) {
        val db = harness.persistenceLayer
        coEvery { db.getBgReadingsDataFromTime(any(), any()) } answers {
            val from = firstArg<Long>(); val asc = secondArg<Boolean>()
            h.bg.filter { it.timestamp in from..now() }.let { if (asc) it else it.reversed() }
        }
        coEvery { db.getBgReadingsDataFromTimeToTime(any(), any(), any()) } answers {
            val from = firstArg<Long>(); val to = minOf(secondArg<Long>(), now()); val asc = thirdArg<Boolean>()
            h.bg.filter { it.timestamp in from..to }.let { if (asc) it else it.reversed() }
        }
        coEvery { db.getBolusesFromTime(any(), any()) } answers {
            val from = firstArg<Long>(); val asc = secondArg<Boolean>()
            h.boluses.filter { it.timestamp in from..now() }.let { if (asc) it else it.reversed() }
        }
        coEvery { db.getCarbsFromTime(any(), any()) } answers {
            val from = firstArg<Long>(); val asc = secondArg<Boolean>()
            h.carbs.filter { it.timestamp in from..now() }.let { if (asc) it else it.reversed() }
        }
        coEvery { db.getTemporaryBasalsStartingFromTime(any(), any()) } answers {
            val from = firstArg<Long>(); val asc = secondArg<Boolean>()
            h.temps.filter { it.timestamp in from..now() }.let { if (asc) it else it.reversed() }
        }
        coEvery { db.getMostRecentCarbByDate() } answers { h.carbs.lastOrNull { it.timestamp <= now() }?.timestamp }
        coEvery { db.getMostRecentCarbAmount() } answers { h.carbs.lastOrNull { it.timestamp <= now() }?.amount }
    }

    /** Every setting at its default, except the ones that describe the child and the pump limits. */
    private fun preferences(meta: JSONObject): Preferences = mockk(relaxed = true) {
        every { get(any<BooleanPreferenceKey>()) } answers { firstArg<BooleanPreferenceKey>().defaultValue }
        every { get(any<DoublePreferenceKey>()) } answers { firstArg<DoublePreferenceKey>().defaultValue }
        every { get(any<IntPreferenceKey>()) } answers { firstArg<IntPreferenceKey>().defaultValue }
        every { get(any<LongPreferenceKey>()) } answers { firstArg<LongPreferenceKey>().defaultValue }
        every { get(any<StringPreferenceKey>()) } answers { firstArg<StringPreferenceKey>().defaultValue }
        every { get(any<UnitDoublePreferenceKey>()) } answers { firstArg<UnitDoublePreferenceKey>().defaultValue }
        every { get(DoubleKey.OApsAIMIweight) } returns meta.getDouble("weightKg")
        every { get(DoubleKey.OApsAIMITDD7) } returns meta.getDouble("tdd")
        every { get(DoubleKey.ApsSmbMaxIob) } returns meta.getDouble("maxIob")
        every { get(DoubleKey.SafetyMaxBolus) } returns meta.getDouble("maxBolus")
        every { get(DoubleKey.ApsMaxBasal) } returns meta.getDouble("maxBasal")
        every { get(IntKey.ApsMaxSmbFrequency) } returns meta.getInt("smbInterval")
        every { get(IntKey.ApsMaxMinutesOfBasalToLimitSmb) } returns meta.getInt("maxSmbMin")
        every { get(IntKey.ApsUamMaxMinutesOfBasalToLimitSmb) } returns meta.getInt("maxUamSmbMin")
        every { get(UnitDoubleKey.ApsLgsThreshold) } returns meta.getDouble("lgs")
        // Settings to try, from the workflow: "Name=value,Name=value" with enum names of BooleanKey,
        // DoubleKey or IntKey.
        System.getenv("AIMI_REPLAY_PREFS").orEmpty().split(',').map { it.trim() }.filter { it.contains('=') && !it.startsWith("LOOP_MIN") && !it.startsWith("AISF_LIVE") && !it.startsWith("SMB_INTERVAL") && !it.startsWith("LATE_BOLUS") && !it.startsWith("NEED_") && !it.startsWith("CARBS_") && !it.startsWith("Z2_") && !it.startsWith("GUARD_") }.forEach { pair ->
            val (name, value) = pair.split('=', limit = 2).map { it.trim() }
            BooleanKey.entries.firstOrNull { it.name == name }?.let { key -> every { get(key) } returns value.toBoolean(); return@forEach }
            DoubleKey.entries.firstOrNull { it.name == name }?.let { key -> every { get(key) } returns value.toDouble(); return@forEach }
            IntKey.entries.firstOrNull { it.name == name }?.let { key -> every { get(key) } returns value.toInt(); return@forEach }
            error("unknown setting $name")
        }
    }

    /**
     * The body model of the closed loop replay. Glucose = the real glucose + what the extra (or missing)
     * insulin of the algorithm would have done, with ISF [isf] and the insulin curve peak 35 min / 5 h
     * (fitted on Eva's fasting periods). Everything else (food, the meal boluses, the day) is in the
     * real glucose already. The real hypo treatments ([removed]) are taken out and the model gives its
     * own ([treats], 6 g, carb sensitivity [csf], absorbed in 30 min after 5 min) when glucose is low.
     * No feedback of glucose on the body: a type 1 body has almost none.
     */
    private inner class Body(val isf: Double, val csf: Double, val removed: List<Pair<Long, Double>>) {
        private val curve = curve(35.0, 5.0)
        private val insulin = ArrayList<Pair<Long, Double>>()
        private var donePointer = 0
        private var doneUnits = 0.0
        val treats = ArrayList<Pair<Long, Double>>()
        /** Extra meal carbs of the CARBS scenario: slow absorption like Eva's meals (peak about 2.5 h, done in 4.5 h). */
        val extraMeals = ArrayList<Pair<Long, Double>>()

        private fun slowAbsorbed(m: Double): Double {
            // Triangle rate: 0 at 0 min, peak at 150 min, 0 at 270 min. Returns the absorbed fraction.
            val a = 150.0; val b = 270.0
            return when {
                m <= 0 -> 0.0
                m <= a -> m * m / (a * b)
                m < b -> 1.0 - (b - m) * (b - m) / ((b - a) * b)
                else -> 1.0
            }
        }

        private var sorted = true

        fun addInsulin(t: Long, u: Double) {
            if (insulin.isNotEmpty() && t < insulin.last().first) sorted = false
            insulin.add(Pair(t, u))
        }

        private val need = ArrayList<Pair<Long, Double>>()

        /** Extra need of the NEED scenario: counts like insulin used up by the body, not like a dose. */
        fun addNeed(t: Long, u: Double) {
            addInsulin(t, -u)
            need.add(Pair(t, u))
        }

        /** Insulin the algorithm gave beyond (or below) the real doses; the NEED part is not a dose. */
        fun insulinBetween(from: Long, to: Long) =
            insulin.filter { it.first in from until to }.sumOf { it.second } + need.filter { it.first in from until to }.sumOf { it.second }

        private fun carbsIn(list: List<Pair<Long, Double>>, ts: Long) =
            list.sumOf { (t, g) -> if (t > ts) 0.0 else g * ((ts - t - 5 * minute) / (30.0 * minute)).coerceIn(0.0, 1.0) }

        fun bgAt(ts: Long, real: Double): Double {
            // Doses older than 5 h act fully; keep their sum so each reading looks only at the last 5 h.
            if (!sorted) { insulin.sortBy { it.first }; sorted = true }
            while (donePointer < insulin.size && ts - insulin[donePointer].first >= 5 * 3_600_000L) {
                doneUnits += insulin[donePointer].second; donePointer++
            }
            var acted = doneUnits
            for (k in donePointer until insulin.size) {
                val (t, u) = insulin[k]
                if (t > ts) break
                acted += u * (1 - curve((ts - t) / 60_000.0).first)
            }
            val meals = extraMeals.sumOf { (t, g) -> if (t > ts) 0.0 else g * slowAbsorbed((ts - t) / 60_000.0) }
            val v = real - isf * acted + csf * (carbsIn(treats, ts) - carbsIn(removed, ts) + meals)
            return v.coerceIn(39.0, 400.0)
        }
    }

    /** Glucose status from the readings up to [now], the way the input file was made. */
    private fun glucoseStatus(bg: List<GV>, bgT: LongArray, now: Long): GlucoseStatusAIMI? {
        val i = bgT.binarySearch(now).let { if (it >= 0) it else -it - 2 }
        if (i < 0 || now - bgT[i] > 12 * minute) return null
        val g0 = bg[i].value
        val last = ArrayList<Double>(); val short = ArrayList<Double>(); val long = ArrayList<Double>()
        var j = i - 1
        while (j >= 0 && bgT[i] - bgT[j] <= 45 * minute) {
            val m = (bgT[i] - bgT[j]) / minute.toDouble()
            val d = (g0 - bg[j].value) / m * 5
            if (m > 2.5 && m < 7.5) last.add(d)
            if (m > 2.5 && m < 17.5) short.add(d) else if (m > 17.5 && m < 42.5) long.add(d)
            j--
        }
        fun avg(a: List<Double>) = if (a.isEmpty()) 0.0 else a.average()
        return GlucoseStatusAIMI(
            glucose = g0, noise = 0.0, delta = if (last.isNotEmpty()) avg(last) else avg(short),
            shortAvgDelta = avg(short), longAvgDelta = avg(long), date = bgT[i]
        )
    }

    private fun prevNowOf(ticks: JSONArray, i: Int) = if (i == 0) ticks.getJSONObject(0).getLong("t") - 5 * minute else ticks.getJSONObject(i - 1).getLong("t")

    /** What AAPS really did at the tick: the model check (the model must give back the real glucose then). */
    private fun realTick(realSmb: List<Pair<Long, Double>>, prev: Long, now: Long, rate: Double?, basal: Double) = RT(
        algorithm = APSResult.Algorithm.AUTO_ISF, runningDynamicIsf = false, timestamp = now,
        units = realSmb.filter { it.first in prev until now }.sumOf { it.second },
        rate = rate ?: basal, duration = 30,
    ).also { it.reason.append("real") }

    /** AutoISF of AAPS (the oref core with Eva's SMB settings). Its ISF factor is the one AAPS had at the tick. */
    private fun runTickAutoIsf(
        det: DetermineBasalAutoISF, tick: JSONObject, meta: JSONObject, now: Long, chained: Chained, gs: GlucoseStatusAIMI, smbOk: Boolean,
        liveVs: Double? = null,
    ): RT {
        val prof = tick.getJSONObject("prof")
        val tt = if (tick.isNull("tt")) null else tick.getDouble("tt")
        val target = tt ?: prof.getDouble("target")
        val vs = liveVs ?: tick.getJSONObject("aaps").optDouble("vs", 0.0).takeIf { it > 0.0 } ?: prof.getDouble("isf")
        val profile = OapsProfileAutoIsf(
            dia = 0.0, min_5m_carbimpact = 0.0, max_iob = meta.getDouble("maxIob"), max_daily_basal = prof.getDouble("basal"),
            max_basal = meta.getDouble("maxBasal"), min_bg = target, max_bg = target, target_bg = target,
            carb_ratio = prof.getDouble("ic"), sens = prof.getDouble("isf"), autosens_adjust_targets = false,
            max_daily_safety_multiplier = 3.0, current_basal_safety_multiplier = 4.0,
            high_temptarget_raises_sensitivity = false, low_temptarget_lowers_sensitivity = false,
            sensitivity_raises_target = false, resistance_lowers_target = false, adv_target_adjustments = false,
            exercise_mode = false, half_basal_exercise_target = 160, maxCOB = 120, skip_neutral_temps = false,
            remainingCarbsCap = 90, enableUAM = true, A52_risk_enable = false, SMBInterval = meta.getInt("smbInterval"),
            enableSMB_with_COB = true, enableSMB_with_temptarget = true, allowSMB_with_high_temptarget = false,
            enableSMB_always = true, enableSMB_after_carbs = true,
            maxSMBBasalMinutes = meta.getInt("maxSmbMin"), maxUAMSMBBasalMinutes = meta.getInt("maxUamSmbMin"),
            bolus_increment = 0.025, carbsReqThreshold = 8, current_basal = prof.getDouble("basal"), temptargetSet = tt != null,
            autosens_max = 1.2, out_units = "mmol/L", lgsThreshold = meta.getDouble("lgs").toInt(), variable_sens = vs,
            autoISF_version = "3.2", enable_autoISF = true, autoISF_max = 1.2, autoISF_min = 0.7,
            bgAccel_ISF_weight = 0.0, bgBrake_ISF_weight = 0.2, pp_ISF_weight = 0.01, lower_ISFrange_weight = 0.0,
            higher_ISFrange_weight = 0.0, dura_ISF_weight = 0.0,
            smb_delivery_ratio = 0.5, smb_delivery_ratio_min = 0.5, smb_delivery_ratio_max = 0.5, smb_delivery_ratio_bg_range = 0.0,
            smb_max_range_extension = 1.0, enableSMB_EvenOn_OddOff_always = false, iob_threshold_percent = 100, profile_percentage = 100,
        )
        return det.determine_basal(
            glucose_status = GlucoseStatusSMB(gs.glucose, 0.0, gs.delta, gs.shortAvgDelta, gs.longAvgDelta, gs.date),
            currenttemp = chained.temp, iob_data_array = chained.iobArray, profile = profile,
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = MealData(
                carbs = tick.getDouble("carbs3h"), mealCOB = tick.getDouble("cob"),
                lastBolusTime = chained.iobArray[0].lastBolusTime, lastCarbTime = tick.getLong("lastCarb")
            ),
            microBolusAllowed = smbOk, currentTime = now, flatBGsDetected = false, autoIsfMode = true, loop_wanted_smb = "AAPS",
            profile_percentage = 100, smb_ratio = 0.5, smb_max_range_extension = 1.0, iob_threshold_percent = 100,
            auto_isf_consoleError = mutableListOf(), auto_isf_consoleLog = mutableListOf(),
        )
    }

    /** More loop cycles: between two recorded cycles, one every [stepMin] minutes, each a copy of the earlier one. */
    private fun expandTicks(src: JSONArray, stepMin: Long): JSONArray {
        val out = JSONArray()
        for (i in 0 until src.length()) {
            val a = src.getJSONObject(i)
            val t0 = a.getLong("t")
            val t1 = if (i + 1 < src.length()) src.getJSONObject(i + 1).getLong("t") else t0 + 5 * minute
            var t = t0
            while (t < t1) {
                out.put(JSONObject(a.toString()).put("t", t))
                t += stepMin * minute
            }
        }
        return out
    }

    /**
     * ISF of AutoISF 3.2.1 (blaqone/JetFoxy port, OpenAPSAutoISFPlugin.autoISF) from the model glucose of the last
     * 47 minutes, one reading a minute (the raw fit path of GlucoseStatusCalculatorAutoIsf, shortest parabola 10 min).
     * Eva's weights: acce 0.1, brake 0.20, lower range 0.15, higher range 0.1, pp 0.01, dura 0.5, min 0.3, max 1.2;
     * autosens ratio 1, no activity, no exercise mode.
     */
    private fun autoIsf321Sens(bg: List<GV>, bgT: LongArray, now: Long, tick: JSONObject,
                              parabolaValues: List<Double>? = null, parabolaMin: Int = 10,
                              weights: AisfWeights = aw, onLegacyBrake: () -> Unit = {},
                              appSignal: GlucoseStatusAIMI? = null): Double {
        require(parabolaValues == null || parabolaValues.size == bg.size)
        require(parabolaMin in setOf(5, 7, 10))
        val prof = tick.getJSONObject("prof")
        val sens = prof.getDouble("isf")
        val target = if (tick.isNull("tt")) prof.getDouble("target") else tick.getDouble("tt")
        val i0 = bgT.binarySearch(now).let { if (it >= 0) it else -it - 2 }
        if (i0 < 4) return sens
        val src = ArrayList<Pair<Long, Double>>()
        var k = i0
        while (k >= 0 && bgT[i0] - bgT[k] <= 60 * minute) { src.add(Pair(bgT[k], bg[k].value)); k-- }
        val gNow = src[0].second
        // dura: minutes the glucose stayed within +-5 % of its running mean
        var sumBG = gNow; var oldAvg = gNow; var minutesDur = 0L; var n = 1
        for (j in 1 until src.size) {
            val (tj, v) = src[j]
            if (v <= 39) continue
            n += 1
            if (((src[0].first - tj) / 60_000.0).roundToInt() - minutesDur > 13) break
            if (v > oldAvg * 0.95 && v < oldAvg * 1.05) { sumBG += v; oldAvg = sumBG / n; minutesDur = ((src[0].first - tj) / 60_000.0).roundToLong() } else break
        }
        // Only this fit receives the experimental signal. Other AutoISF terms retain the original inputs.
        val fitSrc = if (parabolaValues == null) src else src.mapIndexed { j, sample ->
            sample.first to parabolaValues[i0 - j]
        }
        // parabola: best fit over the configured minimum..47 minutes
        var corrMax = 0.0; var a0 = 0.0; var a1 = 0.0; var a2 = 0.0; var acc = 0.0
        var sy = 0.0; var sx = 0.0; var sx2 = 0.0; var sx3 = 0.0; var sx4 = 0.0; var sxy = 0.0; var sx2y = 0.0
        var tiLast = 0.0; var nn = 0
        val time0 = src[0].first
        for (j in fitSrc.indices) {
            val v = fitSrc[j].second
            if (v <= 39) continue
            nn += 1
            val ti = (fitSrc[j].first - time0) / 1000.0
            if (-ti > 47 * 60) break
            if (ti < tiLast - 11.0 * 60) break
            tiLast = ti
            sx += ti; sx2 += ti * ti; sx3 += ti * ti * ti; sx4 += ti * ti * ti * ti; sy += v; sxy += ti * v; sx2y += ti * ti * v
            if (nn > 3 && -ti > parabolaMin * 60) {
                val detH = sx4 * (sx2 * nn - sx * sx) - sx3 * (sx3 * nn - sx * sx2) + sx2 * (sx3 * sx - sx2 * sx2)
                if (detH == 0.0) continue
                val detA = sx2y * (sx2 * nn - sx * sx) - sxy * (sx3 * nn - sx * sx2) + sy * (sx3 * sx - sx2 * sx2)
                val detB = sx4 * (sxy * nn - sy * sx) - sx3 * (sx2y * nn - sy * sx2) + sx2 * (sx2y * sx - sxy * sx2)
                val detC = sx4 * (sx2 * sy - sx * sxy) - sx3 * (sx3 * sy - sx * sx2y) + sx2 * (sx3 * sxy - sx2 * sx2y)
                val a = detA / detH * 300.0 * 300.0; val b = detB / detH * 300.0; val c = detC / detH
                val yMean = sy / nn
                var ss = 0.0; var sr = 0.0
                for (q in 0..j) {
                    val dt = (fitSrc[q].first - time0) / 1000.0 / 300.0
                    ss += (fitSrc[q].second - yMean).let { it * it }
                    sr += (fitSrc[q].second - (a * dt * dt + b * dt + c)).let { it * it }
                }
                val r2 = if (ss != 0.0) 1 - sr / ss else 0.0
                if (r2 >= corrMax) { corrMax = r2; acc = 2 * a; a0 = c; a1 = b; a2 = a }
            }
        }
        // delta as oref: change over the last 5 minutes
        val delta = appSignal?.delta ?: (src.firstOrNull { src[0].first - it.first >= 5 * minute }?.let { gNow - it.second } ?: 0.0)
        val currentBg = appSignal?.glucose ?: gNow
        val bgOff = target + 10.0 - currentBg
        // The shadow uses known Apex rules for neutral sensitivity context. It still uses replay signal and fit inputs.
        fun rounded(value: Double): Double = if (appSignal == null) value else Math.round(value * 10.0) / 10.0
        var acceWeight = 1.0
        if (a2 != 0.0 && corrMax >= 0.9) {
            val rawMinimumTime = -a1 / 2 / a2 * 5
            val mmValue = rounded(a0 - rawMinimumTime * rawMinimumTime / 25 * a2)
            val mmDelta = rounded(rawMinimumTime)
            if (mmDelta > 0 && acc > 0.0 && mmDelta <= 30 && mmValue < target) {
                if (appSignal == null) {
                    onLegacyBrake()
                    acceWeight = -0.20
                } else acceWeight = -weights.brake
            }
        }
        var acceIsf = 1.0; var modified = false
        if (corrMax >= 0.9) {
            val share = 10 * (corrMax - 0.9)
            var cap = 1.0
            if (acceWeight == 1.0 && currentBg < target) {
                if (acc > 0) { if (acc > 1) cap = 0.5; acceWeight = weights.brake } else if (acc < 0) acceWeight = weights.acce
            } else if (acceWeight == 1.0) {
                if (acc < 0) acceWeight = weights.brake else if (acc > 0) acceWeight = weights.acce
            }
            acceIsf = 1.0 + acc * cap * acceWeight * share
            if (acceIsf != 1.0) modified = true
        }
        val bgIsf = 1 + aisfInterpolate(100 - bgOff, weights)
        fun limit(lift: Double): Double { val l = lift.coerceIn(weights.min, weights.max); return if (l >= 1) maxOf(l, 1.0) else minOf(l, 1.0) }
        if (bgIsf < 1.0) {
            val lift = if (acceIsf > 1.0) bgIsf * acceIsf else minOf(bgIsf, acceIsf)
            return minOf(720.0, rounded(sens / limit(lift)))
        } else if (bgIsf > 1.0) modified = true
        var ppIsf = 1.0
        if (bgOff <= 0.0 && (appSignal?.shortAvgDelta ?: delta) >= 0) { ppIsf = 1.0 + maxOf(0.0, delta * weights.pp); if (ppIsf != 1.0) modified = true }
        var duraIsf = 1.0
        if (minutesDur >= 10 && oldAvg > target) { duraIsf += minutesDur / 60.0 * (weights.dura / target) * (oldAvg - target); modified = true }
        if (!modified) return rounded(sens)
        var lift = maxOf(duraIsf, maxOf(bgIsf, maxOf(acceIsf, ppIsf)))
        if (acceIsf < 1.0) lift *= acceIsf
        return rounded(sens / limit(lift))
    }

    private fun aisfInterpolate(x: Double, weights: AisfWeights = aw): Double {
        val px = doubleArrayOf(50.0, 60.0, 80.0, 90.0, 100.0, 110.0, 150.0, 180.0, 200.0)
        val py = doubleArrayOf(-0.5, -0.5, -0.3, -0.2, 0.0, 0.0, 0.5, 0.7, 0.7)
        val v = when {
            x < px[0] -> py[0] + (py[1] - py[0]) / (px[1] - px[0]) * (x - px[0])
            x > px.last() -> py[7] + (py[8] - py[7]) / (px[8] - px[7]) * (x - px[7])
            else -> {
                var r = py.last()
                for (i in 1 until px.size) if (x <= px[i]) { r = py[i - 1] + (py[i] - py[i - 1]) / (px[i] - px[i - 1]) * (x - px[i - 1]); break }
                r
            }
        }
        return v * (if (x > 100) weights.higher else weights.lower)
    }

    private class Chained(val iobArray: Array<IobTotal>, val cur: Double, val fut: Double, val lag: Double, val hist: Double, val temp: CurrentTemp)

    private fun chainedInputs(chain: Chain, tick: JSONObject, now: Long): Chained {
        val prof = tick.getJSONObject("prof")
        val peak = prof.getDouble("peak")
        val diaH = prof.getDouble("dia")
        val f = curve(peak, diaH)
        val diaMs = (diaH * 3_600_000).toLong()
        val active = chain.activeTemp(now)
        val doses = chain.doses(now, diaMs, until = maxOf(now, active?.end ?: now))
        val lastBolus = (chain.manual + chain.realBefore + chain.ownSmb).filter { it.first <= now }.maxOfOrNull { it.first } ?: 0L
        fun at(whenMs: Long): Triple<Double, Double, Double> {
            var iob = 0.0; var act = 0.0
            for ((t, u) in doses) {
                if (t > whenMs) continue
                val (i, a) = f((whenMs - t) / 60_000.0)
                iob += i * u; act += a * u
            }
            return Triple(iob, act, 0.0)
        }
        // With a zero temp from now on for 4 h, as AAPS gives oref for its zero temp prediction.
        val zeroDoses = chain.doses(now, diaMs, until = now) + (0 until 48).map { k ->
            val p = now + k * 5 * minute
            Pair(p + 150_000L, -chain.basalAt(p) * 5 / 60.0)
        }
        fun atZero(whenMs: Long): Pair<Double, Double> {
            var iob = 0.0; var act = 0.0
            for ((t, u) in zeroDoses) {
                if (t > whenMs) continue
                val (i, a) = f((whenMs - t) / 60_000.0)
                iob += i * u; act += a * u
            }
            return Pair(iob, act)
        }
        val iobArray = Array(48) { k ->
            val (i, a, _) = at(now + k * 5 * minute)
            val (zi, za) = atZero(now + k * 5 * minute)
            IobTotal(
                time = now + k * 5 * minute, iob = i, activity = a, lastBolusTime = lastBolus,
                iobWithZeroTemp = IobTotal(time = now + k * 5 * minute, iob = zi, activity = za)
            )
        }
        fun sum(offsets: List<Int>) = offsets.sumOf { at(now + it * minute).second }
        val pk = maxOf(peak.toInt(), 35)
        val temp = if (active != null)
            CurrentTemp(duration = ((active.end - now) / minute).toInt(), rate = active.rate, minutesrunning = ((now - active.start) / minute).toInt())
        else CurrentTemp(duration = 0, rate = prof.getDouble("basal"), minutesrunning = 0)
        return Chained(
            iobArray = iobArray,
            cur = sum((4 downTo 0).toList()),
            fut = sum((-4..0).map { pk - it }),
            lag = sum((-4..0).map { -10 - it }),
            hist = sum((-2..2).map { -20 - it }),
            temp = temp,
        )
    }

    private fun runTick(
        harness: DetermineBasalAimiScenarioTestHarness, tick: JSONObject, meta: JSONObject, now: Long, chained: Chained,
        gsSim: GlucoseStatusAIMI?, smbOk: Boolean,
    ) =
        run {
            val gs = tick.getJSONObject("gs")
            val prof = tick.getJSONObject("prof")
            val iobArray = chained.iobArray
            val lastBolus = iobArray[0].lastBolusTime
            val tt = if (tick.isNull("tt")) null else tick.getDouble("tt")
            val target = tt ?: prof.getDouble("target")
            val profile = OapsProfileAimi(
                dia = prof.getDouble("dia"),
                min_5m_carbimpact = 0.0,
                max_iob = meta.getDouble("maxIob"),
                max_daily_basal = prof.getDouble("basal"),
                max_basal = meta.getDouble("maxBasal"),
                min_bg = target,
                max_bg = target,
                target_bg = target,
                carb_ratio = prof.getDouble("ic"),
                sens = prof.getDouble("isf"),
                autosens_adjust_targets = false,
                max_daily_safety_multiplier = 3.0,
                current_basal_safety_multiplier = 4.0,
                high_temptarget_raises_sensitivity = false,
                low_temptarget_lowers_sensitivity = false,
                sensitivity_raises_target = false,
                resistance_lowers_target = false,
                adv_target_adjustments = false,
                exercise_mode = false,
                half_basal_exercise_target = 160,
                maxCOB = 120,
                skip_neutral_temps = false,
                remainingCarbsCap = 90,
                enableUAM = true,
                A52_risk_enable = false,
                SMBInterval = meta.getInt("smbInterval"),
                enableSMB_with_COB = true,
                enableSMB_with_temptarget = true,
                allowSMB_with_high_temptarget = false,
                enableSMB_always = true,
                enableSMB_after_carbs = true,
                maxSMBBasalMinutes = meta.getInt("maxSmbMin"),
                maxUAMSMBBasalMinutes = meta.getInt("maxUamSmbMin"),
                bolus_increment = 0.025,
                carbsReqThreshold = 8,
                current_basal = prof.getDouble("basal"),
                temptargetSet = tt != null,
                autosens_max = 1.2,
                out_units = "mmol/L",
                lgsThreshold = meta.getDouble("lgs").toInt(),
                variable_sens = prof.getDouble("isf"),
                insulinDivisor = 75,
                TDD = meta.getDouble("tdd"),
                peakTime = prof.getDouble("peak"),
                futureActivity = chained.fut,
                sensorLagActivity = chained.lag,
                historicActivity = chained.hist,
                currentActivity = chained.cur,
            )
            harness.engine.determine_basal(
                glucose_status = gsSim ?: GlucoseStatusAIMI(
                    glucose = gs.getDouble("g"), noise = 0.0, delta = gs.getDouble("d"),
                    shortAvgDelta = gs.getDouble("sad"), longAvgDelta = gs.getDouble("lad"), date = gs.getLong("t")
                ),
                currenttemp = chained.temp,
                iob_data_array = iobArray,
                pkpd_iob_data_array = iobArray,
                effective_dia_hours = prof.getDouble("dia"),
                effective_peak_minutes = prof.getDouble("peak"),
                profile = profile,
                autosens_data = AutosensResult(ratio = 1.0),
                mealData = MealData(
                    carbs = tick.getDouble("carbs3h"), mealCOB = tick.getDouble("cob"),
                    lastBolusTime = lastBolus, lastCarbTime = tick.getLong("lastCarb")
                ),
                // As AAPS had it: the automations switched SMBs off on a quarter of the cycles.
                microBolusAllowed = smbOk,
                currentTime = now,
                flatBGsDetected = false,
                dynIsfMode = false,
                uiInteraction = mockk<UiInteraction>(relaxed = true),
                extraDebug = "history replay",
            )
        }
}
// Compile-gate marker: no replay behavior change.


// TEST SOURCE ONLY: copied from UKF blob 99730cf447e8f9cf07b5ce1fef00711a98a579f2; only spacing gate 2.0 -> 1.0, class/DI and resource alias adapted. No production binding.
private class LabMinuteUkfCandidate(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    private val persistenceLayer: PersistenceLayer
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.SMOOTHING)
        .icon(Icons.Default.Timeline)
        .pluginName(UkfR.string.UKF_name)
        .shortName(UkfR.string.smoothing_shortname)
        .description(UkfR.string.description_UKF),
    ownPreferences = listOf(UkfLongNonKey::class.java, UkfIntNonKey::class.java, UkfDoubleNonKey::class.java),
    aapsLogger, rh, preferences
), Smoothing {

    // ============================================================
    // UKF CONFIGURATION
    // ============================================================

    // State dimension.
    private val n = 2

    // UKF parameters (Merwe's scaled formulation).
    private val alpha = 0.1
    private val beta = 2.0
    private val kappa = 0.0

    // Derived parameters.
    private val lambda = alpha * alpha * (n + kappa) - n
    private val gamma = sqrt(n + lambda)

    // Sigma point weights.
    private val wm = DoubleArray(2 * n + 1)
    private val wc = DoubleArray(2 * n + 1)

    // FIXED process noise covariances - tuned for realistic glucose dynamics.
    // These values must accommodate meal responses (rapid rises) and insulin action (rapid falls).
    // Increased significantly from original to handle real-world glucose variability.
    private val q = doubleArrayOf(
        1.0, 0.0,     // Glucose process noise
        0.0, 0.35     // Rate process noise
    )

    // Initial measurement noise (conservative starting point).
    private val rInit = 25.0  // ~5 mg/dL std dev - assumes moderate sensor quality.

    // Adaptive R bounds (variance, mg/dL^2).
    private val rMin = 16.0   // ~4 mg/dL std dev - excellent sensor.
    private val rMax = 225.0  // ~15 mg/dL std dev - poor sensor.
    private val rEffMax = 400.0

    // R adaptation window length for innovation statistics.
    private val innovationWindow = 18  // ≈90 minutes at 5‑min intervals.

    // Chi-squared based outlier detection (99.99% confidence, 1 DOF).
    private val chiSquaredThreshold = 15.13  // Statistically rigorous.
    private val outlierAbsolute = 65.0        // Absolute safety limit (mg/dL).

    // Covariance limits (tighter for faster recovery).
    private val maxGlucoseVariance = 400.0  // Max 20 mg/dL std dev.
    private val maxRateVariance = 4.0       // Max 2 mg/dL/min std dev.

    // Innovation-based validation - detect parameter corruption.
    private val innovationResetThreshold = 12.0   // Reset if avg innovation > 12.
    private val innovationValidationSamples = 15  // Need 15 samples before validating.

    // Gap handling.
    private val minorGapThreshold = 7.0       // Minutes - bridge with prediction.
    private val majorGapThreshold = 60.0      // Minutes - segment data.
    private val rateDecayTimeConstant = 30.0 // Minutes - physiological decay.

    // Hoisted constant for millis → minutes conversion to avoid repeated literal expressions.
    private val millisPerMinute = 1000.0 * 60.0

    private fun rateDamp(dt: Double): Double = exp(-dt / rateDecayTimeConstant)

    // ============================================================
    // DATA STRUCTURES
    // ============================================================

    /**
     * Represents a continuous segment of glucose data without major gaps.
     *
     * @property startIdx index of the newest point in the segment (inclusive).
     * @property endIdx index of the oldest point in the segment (inclusive).
     */
    private data class DataSegment(
        val startIdx: Int,
        val endIdx: Int
    )

    /**
     * Internal data class for storing filter state during the forward pass.
     * Used by the RTS smoother to perform backward smoothing.
     *
     * @property x state estimate before update [glucose, rate].
     * @property p state covariance before update (2x2 in row-major).
     * @property xPred predicted state [glucose, rate].
     * @property pPred predicted covariance (2x2 in row-major).
     * @property dt time step used for this prediction (minutes).
     */
    private data class FilterState(
        val x: DoubleArray,
        val p: DoubleArray,
        val xPred: DoubleArray,
        val pPred: DoubleArray,
        val dt: Double
    ) {

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is FilterState) return false
            if (!x.contentEquals(other.x)) return false
            if (!p.contentEquals(other.p)) return false
            if (!xPred.contentEquals(other.xPred)) return false
            if (!pPred.contentEquals(other.pPred)) return false
            return dt == other.dt
        }

        override fun hashCode(): Int {
            var result = x.contentHashCode()
            result = 31 * result + p.contentHashCode()
            result = 31 * result + xPred.contentHashCode()
            result = 31 * result + pPred.contentHashCode()
            result = 31 * result + dt.hashCode()
            return result
        }
    }

    // ============================================================
    // PERSISTENT STATE
    // ============================================================

    // Learned measurement noise (variance).
    private var learnedR = rInit

    // Innovation tracking.
    // - innovations: normalized innovation squared ν² / (P[0] + R).
    // - rawInnovationVariance: raw innovation squared ν².
    // - predVarHistory: history of predicted variance P_pred[0].
    private val innovations = ArrayDeque<Double>(innovationWindow + 1)
    private val rawInnovationVariance = ArrayDeque<Double>(innovationWindow + 1)
    private val predVarHistory = ArrayDeque<Double>(innovationWindow + 1)

    // Session tracking.
    private var lastProcessedTimestamp: Long = 0
    private var lastSensorChangeTimestamp: Long = 0
    private var sensorSessionId: Int = 0
    private var sessionMeasurementCount: Long = 0
    private var sessionOutlierCount: Long = 0

    // Consecutive outlier counter (currently used only for diagnostics).
    private var consecutiveOutliers = 0

    // Event system.
    private val resetRequested = AtomicBoolean(false)
    private var scope: CoroutineScope? = null

    // ============================================================
    // INITIALIZATION
    // ============================================================

    init {
        // Initialize sigma point weights.
        wm[0] = lambda / (n + lambda)
        wc[0] = lambda / (n + lambda) + (1 - alpha * alpha + beta)
        val w = 1.0 / (2.0 * (n + lambda))
        for (i in 1 until 2 * n + 1) {
            wm[i] = w
            wc[i] = w
        }

        // Load persisted parameters.
        loadPersistedParameters()
    }

    override suspend fun onStart() {
        super.onStart()
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = newScope

        // Subscribe to therapy events and load initial sensor state.
        persistenceLayer.observeChanges(TE::class.java)
            .onEach {
                checkForSensorChange()
            }
            .launchIn(newScope)

        newScope.launch {
            loadLastSensorChange()
        }
    }

    // ============================================================
    // PARAMETER PERSISTENCE
    // ============================================================

    /**
     * Load learned R parameter and session metadata from SharedPreferences.
     *
     * Q is never loaded; it is always the fixed physiological value defined in this class.
     */
    private fun loadPersistedParameters() {
        try {
            val lastSaved = preferences.get(UkfLongNonKey.LastSavedTimestamp)
            val savedSensorChange = preferences.get(UkfLongNonKey.LastSensorChangeTimestamp)

            if (lastSaved > 0) {
                lastSensorChangeTimestamp = savedSensorChange
                lastProcessedTimestamp = preferences.get(UkfLongNonKey.LastProcessedTimestamp)
                learnedR = preferences.get(UkfDoubleNonKey.LearnedR)
                sensorSessionId = preferences.get(UkfIntNonKey.SessionId)

                // Validate loaded R.
                if (learnedR !in rMin..rMax) {
                    aapsLogger.info(
                        LTag.GLUCOSE,
                        "UKF: Loaded R ($learnedR) out of bounds, resetting to R_INIT"
                    )
                    learnedR = rInit
                }

                aapsLogger.info(
                    LTag.GLUCOSE,
                    "UKF: Loaded session $sensorSessionId " +
                        "(R=${String.format(Locale.US, "%.1f", learnedR)}, " +
                        "Q_glucose=${String.format(Locale.US, "%.2f", q[0])} [FIXED], " +
                        "Q_rate=${String.format(Locale.US, "%.4f", q[3])} [FIXED])"
                )
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.GLUCOSE, "UKF: Failed to load persisted parameters", e)
            // Reset to defaults on error.
            learnedR = rInit
        }
    }

    /**
     * Save learned R parameter and session metadata to SharedPreferences.
     *
     * Called whenever new data has been processed.
     * Q is never saved; it is always the fixed physiological value defined in this class.
     */
    private fun savePersistedParameters() {
        try {
            preferences.put(UkfLongNonKey.LastSavedTimestamp, System.currentTimeMillis())
            preferences.put(UkfLongNonKey.LastSensorChangeTimestamp, lastSensorChangeTimestamp)
            preferences.put(UkfLongNonKey.LastProcessedTimestamp, lastProcessedTimestamp)
            preferences.put(UkfDoubleNonKey.LearnedR, learnedR)
            preferences.put(UkfIntNonKey.SessionId, sensorSessionId)

            aapsLogger.debug(
                LTag.GLUCOSE,
                "UKF: Saved learned R for session $sensorSessionId"
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.GLUCOSE, "UKF: Failed to save persisted parameters", e)
        }
    }

    // ============================================================
    // SENSOR CHANGE DETECTION
    // ============================================================

    /**
     * Load the most recent sensor change timestamp from the database.
     *
     * Called on plugin initialization and after therapy event changes.
     * Queries the last 30 days of therapy events for SENSOR_CHANGE entries.
     */
    private suspend fun loadLastSensorChange() {
        try {
            val therapyEvents = persistenceLayer.getTherapyEventDataFromTime(
                System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000,
                false
            )
            val latestSensorChange = therapyEvents
                .filter { it.type == TE.Type.SENSOR_CHANGE }
                .maxByOrNull { it.timestamp }

            latestSensorChange?.let { sensorChange ->
                if (sensorChange.timestamp > lastSensorChangeTimestamp) {
                    aapsLogger.info(
                        LTag.GLUCOSE,
                        "UKF: Detected sensor change at ${sensorChange.timestamp}"
                    )
                    lastSensorChangeTimestamp = sensorChange.timestamp

                    // If the sensor changed after the last processed reading, schedule a reset.
                    if (lastProcessedTimestamp > 0 &&
                        sensorChange.timestamp > lastProcessedTimestamp
                    ) {
                        aapsLogger.info(
                            LTag.GLUCOSE,
                            "UKF: Sensor changed after last processing, " +
                                "scheduling learning reset"
                        )
                        resetRequested.set(true)
                    }
                }
            }
        } catch (throwable: Throwable) {
            aapsLogger.error(
                LTag.GLUCOSE,
                "UKF: Error loading sensor change history",
                throwable
            )
        }
    }

    /**
     * Check for new sensor change events since the last known sensor change.
     *
     * Called when TE changes are observed to limit the query to
     * events after [lastSensorChangeTimestamp].
     */
    private fun checkForSensorChange() {
        scope?.launch {
            try {
                val therapyEvents = persistenceLayer.getTherapyEventDataFromTime(lastSensorChangeTimestamp, false)
                val newSensorChanges = therapyEvents.filter {
                    it.type == TE.Type.SENSOR_CHANGE &&
                        it.timestamp > lastSensorChangeTimestamp
                }

                if (newSensorChanges.isNotEmpty()) {
                    val latestChange = newSensorChanges.maxByOrNull { it.timestamp }!!
                    aapsLogger.info(
                        LTag.GLUCOSE,
                        "UKF: New sensor change at ${latestChange.timestamp}"
                    )
                    lastSensorChangeTimestamp = latestChange.timestamp
                    resetRequested.set(true)
                }
            } catch (throwable: Throwable) {
                aapsLogger.error(
                    LTag.GLUCOSE,
                    "UKF: Error checking for sensor changes",
                    throwable
                )
            }
        }
    }

    /**
     * Cleanup when the plugin stops.
     *
     * Called automatically by the plugin framework.
     */
    override suspend fun onStop() {
        scope?.cancel()
        scope = null
        super.onStop()
    }

    // ============================================================
    // RESET LOGIC
    // ============================================================

    /**
     * Determine if learning should be reset.
     *
     * Uses actual sensor change events plus innovation-based validation.
     *
     * Reset conditions:
     * 1. Reset explicitly requested by the sensor change event listener.
     * 2. First ever call (lastProcessedTimestamp == 0).
     * 3. Timestamp corruption (time went backwards).
     * 4. Very large gaps (> 24 h) as a safety fallback for missed events.
     * 5. Severely corrupted R (detected via innovation statistics).
     *
     * @param currentTimestamp timestamp of the most recent glucose reading.
     * @return true if learning parameters should be reset to initial values.
     */
    private fun shouldResetLearning(currentTimestamp: Long): Boolean {
        if (resetRequested.getAndSet(false)) {
            aapsLogger.info(LTag.GLUCOSE, "UKF: Learning reset requested by sensor change event")
            return true
        }

        if (lastProcessedTimestamp == 0L) {
            aapsLogger.info(LTag.GLUCOSE, "UKF: First call, initializing learning")
            return true
        }

        val timeDiffMinutes = (currentTimestamp - lastProcessedTimestamp) / millisPerMinute

        if (timeDiffMinutes < 0) {
            aapsLogger.info(LTag.GLUCOSE, "UKF: Timestamp went backwards, resetting learning")
            return true
        }

        if (timeDiffMinutes > 1440.0) {
            aapsLogger.info(
                LTag.GLUCOSE,
                "UKF: Very large gap (${timeDiffMinutes.toInt()} min), resetting"
            )
            return true
        }

        // Check for severely mis-tuned R based on innovation statistics.
        if (innovations.size >= innovationValidationSamples) {
            val avgInnovation = innovations.average()
            if (avgInnovation > innovationResetThreshold) {
                aapsLogger.info(
                    LTag.GLUCOSE,
                    "UKF: Severely mis-tuned parameters " +
                        "(avg innovation: ${String.format(Locale.US, "%.1f", avgInnovation)}), " +
                        "resetting (R was ${String.format(Locale.US, "%.1f", learnedR)})"
                )
                return true
            }
        }

        return false
    }

    /**
     * Reset learned R parameter and session statistics to initial values.
     *
     * Called when the sensor changes or significant data anomalies are detected.
     * Clears innovation history and increments session ID; Q remains fixed.
     */
    private fun resetLearning() {
        learnedR = rInit
        innovations.clear()
        rawInnovationVariance.clear()
        predVarHistory.clear()
        sensorSessionId++
        sessionMeasurementCount = 0
        sessionOutlierCount = 0
        consecutiveOutliers = 0

        aapsLogger.info(
            LTag.GLUCOSE,
            "UKF: Learning reset complete (session $sensorSessionId, " +
                "R=${String.format(Locale.US, "%.1f", learnedR)}, " +
                "Q_glucose=${String.format(Locale.US, "%.2f", q[0])} [FIXED], " +
                "Q_rate=${String.format(Locale.US, "%.4f", q[3])} [FIXED])"
        )

        // Save the reset state.
        savePersistedParameters()
    }

    // ============================================================
    // MAIN FILTERING API
    // ============================================================

    override suspend fun smooth(
        data: MutableList<InMemoryGlucoseValue>,
        @Suppress("UNUSED_PARAMETER") context: SmoothingContext
    ): MutableList<InMemoryGlucoseValue> {
        if (data.isEmpty()) return data

        try {
            return smoothInternal(data)
        } catch (e: Exception) {
            aapsLogger.error(
                LTag.GLUCOSE,
                "UKF: Error during smoothing, falling back to raw values",
                e
            )
            copyRawToSmoothed(data)
            return data
        }
    }

    /**
     * Split data into segments at major gaps (>60 min).
     *
     * Each segment is filtered and smoothed independently to avoid spanning
     * long gaps or invalid regions.
     */
    private fun findDataSegments(data: List<InMemoryGlucoseValue>): List<DataSegment> {
        if (data.size < 2) return emptyList()

        val segments = mutableListOf<DataSegment>()
        var segmentStart = 0

        for (i in 0 until data.size - 1) {
            val timeDiff = (data[i].timestamp - data[i + 1].timestamp) / millisPerMinute

            // Segment at major gaps (>60 min), invalid spacing, or error code.
            if (timeDiff !in 1.0..majorGapThreshold || data[i].value == 38.0) {
                // Close current segment if it has enough points.
                if (i - segmentStart >= 2) {
                    segments.add(DataSegment(segmentStart, i))
                }
                // Next segment starts after the gap.
                segmentStart = i + 1
            }
        }

        // Add final segment.
        if (data.size - segmentStart >= 2) {
            segments.add(DataSegment(segmentStart, data.size - 1))
        }

        return segments
    }

    private fun smoothInternal(data: MutableList<InMemoryGlucoseValue>): MutableList<InMemoryGlucoseValue> {
        if (shouldResetLearning(data[0].timestamp)) {
            resetLearning()
        }

        val segments = findDataSegments(data)

        if (segments.isEmpty()) {
            copyRawToSmoothed(data)
            return data
        }

        aapsLogger.debug(LTag.GLUCOSE, "UKF: Processing ${segments.size} data segments")

        // Track new measurements across all segments.
        val previousTimestamp = lastProcessedTimestamp
        lastProcessedTimestamp = data[0].timestamp

        // Process each segment independently.
        for ((idx, segment) in segments.withIndex()) {
            val segmentSize = segment.endIdx - segment.startIdx + 1
            aapsLogger.debug(
                LTag.GLUCOSE,
                "UKF: Segment $idx: $segmentSize points " +
                    "(idx ${segment.startIdx} to ${segment.endIdx})"
            )

            processSegment(data, segment.startIdx, segment.endIdx, previousTimestamp)
        }

        // Fill any unprocessed points with calibration-corrected raw values.
        for (i in data.indices) {
            if (data[i].smoothed == 0.0) {  // Not yet processed.
                data[i].smoothed = max(data[i].calibratedOrValue, 39.0)
                data[i].trendArrow = TrendArrow.NONE
            }
        }

        // Periodic logging.
        if (sessionMeasurementCount % 100 == 0L && sessionMeasurementCount > 0) {
            val sessionOutlierRate =
                sessionOutlierCount.toDouble() / sessionMeasurementCount
            val avgInnovation =
                if (innovations.isNotEmpty()) innovations.average() else 0.0
            aapsLogger.info(
                LTag.GLUCOSE,
                "UKF: Session $sensorSessionId, $sessionMeasurementCount measurements, " +
                    "R=${String.format(Locale.US, "%.1f", learnedR)} [ADAPTIVE], " +
                    "Q_glucose=${String.format(Locale.US, "%.2f", q[0])} [FIXED], " +
                    "Q_rate=${String.format(Locale.US, "%.4f", q[3])} [FIXED], " +
                    "AvgInnovation=${String.format(Locale.US, "%.2f", avgInnovation)}, " +
                    "OutlierRate=${String.format(Locale.US, "%.1f%%", sessionOutlierRate * 100)}"
            )
        }

        // Save if we processed new data.
        val newDataProcessed = data.any { it.timestamp > previousTimestamp }
        if (newDataProcessed && sessionMeasurementCount > 0) {
            val diagnostics = mapOf(
                "session_id" to sensorSessionId,
                "measurements" to sessionMeasurementCount,
                "outliers" to sessionOutlierCount,
                "outlier_rate" to (sessionOutlierCount.toDouble() / sessionMeasurementCount),
                "R_learned" to learnedR,
                "R_stdev_equiv" to sqrt(learnedR),
                "avg_innovation" to if (innovations.isNotEmpty()) innovations.average() else 0.0,
                "innovation_count" to innovations.size,
                "consecutive_outliers" to consecutiveOutliers,
                "segments_processed" to segments.size
            )
            aapsLogger.debug(LTag.GLUCOSE, "UKF_DIAGNOSTICS: $diagnostics")
        }

        if (newDataProcessed) {
            savePersistedParameters()
        }

        return data
    }

    /**
     * Process a single continuous segment of data.
     *
     * Runs a forward UKF pass and backward RTS smoother over the segment only.
     */
    private fun processSegment(
        data: MutableList<InMemoryGlucoseValue>,
        startIdx: Int,           // Newest point in segment.
        endIdx: Int,             // Oldest point in segment.
        previousTimestamp: Long  // For tracking new measurements.
    ) {
        val segmentSize = endIdx - startIdx + 1
        if (segmentSize < 2) {
            data[startIdx].smoothed = max(data[startIdx].calibratedOrValue, 39.0)
            data[startIdx].trendArrow = TrendArrow.NONE
            return
        }

        // Initialize state from the oldest point in the segment.
        val initialGlucose = data[endIdx].calibratedOrValue
        var initialRate = 0.0

        if (endIdx > 0) {
            val dt = (data[endIdx - 1].timestamp - data[endIdx].timestamp) / millisPerMinute
            if (dt in 3.0..7.0) {
                initialRate = (data[endIdx - 1].calibratedOrValue - data[endIdx].calibratedOrValue) / dt
                initialRate = initialRate.coerceIn(-4.0, 4.0)
            }
        }

        val x = doubleArrayOf(initialGlucose, initialRate)
        val p = doubleArrayOf(16.0, 0.0, 0.0, 1.0)
        var r = learnedR

        val forwardStates = ArrayDeque<FilterState>(segmentSize)
        val forwardResults = DoubleArray(segmentSize)
        forwardResults[segmentSize - 1] = x[0]

        var segmentNewMeasurements = 0
        var segmentOutliers = 0

        // Local 2-of-3 same-sign gate for trend persistence (>2σ).
        val recentSigns = ArrayDeque<Int>(3)

        // === FORWARD PASS (within segment only) ===
        for (i in (endIdx - 1) downTo startIdx) {
            val dt = (data[i].timestamp - data[i + 1].timestamp) / millisPerMinute

            // Handle minor gaps within the segment.
            if (dt > minorGapThreshold && dt <= majorGapThreshold) {
                x[1] *= rateDamp(dt)
                aapsLogger.debug(
                    LTag.GLUCOSE,
                    "UKF: Bridging ${String.format(Locale.US, "%.1f", dt)} min gap within segment"
                )
            }

            // Covariance sanity checks.
            p[0] = p[0].coerceIn(0.1, maxGlucoseVariance)
            p[3] = p[3].coerceIn(0.001, maxRateVariance)

            // Use the real dt here; all process noise comes from predict().
            val dtUsed = dt

            // One-step prediction with fixed Q (base prediction).
            val (xPredBase, pPredBase) = predict(x, p, q, dtUsed)

            // Sentinel check (xDrip error code 38.0) must use raw .value, not calibrated;
            // the Kalman measurement itself uses .calibratedOrValue.
            val rawValue = data[i].value
            val z = data[i].calibratedOrValue

            // Skip only error code values (e.g., 38 mg/dL).
            if (rawValue <= 38.0) {
                // For smoothing, still record the pre-update state and prediction.
                val stateBefore = FilterState(
                    x.copyOf(),
                    p.copyOf(),
                    xPredBase.copyOf(),
                    pPredBase.copyOf(),
                    dtUsed
                )

                x[0] = xPredBase[0]
                x[1] = xPredBase[1]
                p[0] = pPredBase[0]
                p[1] = pPredBase[1]
                p[2] = pPredBase[2]
                p[3] = pPredBase[3]

                val resultIdx = i - startIdx
                forwardResults[resultIdx] = x[0]
                forwardStates.addFirst(stateBefore)
                continue
            }

            // --- Innovation stats (pre-inflation, for gating only) ---
            val innovation = z - xPredBase[0]
            val innovationVarianceRaw = pPredBase[0] + r
            val stdRaw = sqrt(innovationVarianceRaw)
            val normRaw = innovation / stdRaw
            val isNewData = data[i].timestamp > previousTimestamp

            // Maintain 2-of-3 same-sign gate for trend persistence at >2σ.
            val sign = when {
                normRaw > 0.0 -> 1
                normRaw < 0.0 -> -1
                else          -> 0
            }

            if (recentSigns.size == 3) recentSigns.removeLast()
            recentSigns.addFirst(if (abs(normRaw) > 2.0) sign else 0)
            val sameSignCount = if (sign == 0) 0 else recentSigns.count { it == sign }
            val qInflateAllowed = sameSignCount >= 2

            val absn = abs(normRaw)

            // --- Measurement noise inflation (R_eff) ---
            // Huber-like per-sample R inflation with soft caps.
            val rScale = 1.0 + max(0.0, absn - 2.0) // Grows linearly beyond 2σ.
            val rEff = min(r * rScale, min(r + 100.0, rEffMax)) // Gentle ceiling.

            // --- Process noise inflation (Q) for real trends ---
            // Temporary Q inflation: prioritize rate agility, keep glucose bounded.
            val zScore = absn.coerceAtLeast(1.0)
            val qScale = if (qInflateAllowed) zScore.coerceIn(1.0, 3.0) else 1.0
            val tempQ = if (qScale > 1.0) {
                q.copyOf().apply {
                    this[0] = q[0] * min(qScale, 2.0) // Modest glucose variance.
                    this[3] = q[3] * qScale          // Agile slope.
                }
            } else {
                q
            }

            // Re-predict if Q inflated, then update with R_eff.
            val (xPredEff, pPredEff) =
                if (qScale > 1.0) predict(x, p, tempQ, dtUsed) else Pair(xPredBase, pPredBase)

            // Store prediction for RTS smoothing (uses the effective prediction).
            val stateBefore = FilterState(
                x.copyOf(),
                p.copyOf(),
                xPredEff.copyOf(),
                pPredEff.copyOf(),
                dtUsed
            )

            // Effective innovation variance used by the filter (PPredEff + R_eff).
            val innovationVarianceEff = pPredEff[0] + rEff
            val mahalSqEff = (innovation * innovation) / innovationVarianceEff

            // Track predicted variance history for adaptive-R.
            predVarHistory.addFirst(pPredEff[0])
            if (predVarHistory.size > innovationWindow) predVarHistory.removeLast()

            // UKF update with effective parameters.
            update(xPredEff, pPredEff, z, rEff, x, p)

            // Track innovations for adaptive-R and reset logic using effecgtive variance.
            trackInnovation(innovation, innovationVarianceEff)

            // Pause R learning during real trend and on very large residuals.
            val skipRUpdate = qInflateAllowed || absn > 3.0
            if (!skipRUpdate) {
                r = adaptMeasurementNoise(r, innovations, rawInnovationVariance)
            }

            // Diagnostics on outliers, using effective covariance.
            if (mahalSqEff > chiSquaredThreshold || abs(innovation) > outlierAbsolute) {
                aapsLogger.debug(
                    LTag.GLUCOSE,
                    "UKF: Outlier detected - χ²=${String.format(Locale.US, "%.2f", mahalSqEff)}, " +
                        "innovation=${String.format(Locale.US, "%.1f", innovation)}, " +
                        "P[0]=${String.format(Locale.US, "%.1f", p[0])}"
                )
            }

            if (isNewData) {
                segmentNewMeasurements++
                sessionMeasurementCount++
                if (mahalSqEff > chiSquaredThreshold || abs(innovation) > outlierAbsolute) {
                    segmentOutliers++
                    sessionOutlierCount++
                }
            }

            // Logging with effective parameters (just switch to xPredEff for consistency).
            aapsLogger.warn(
                LTag.GLUCOSE,
                "UKF: live R=${String.format(Locale.US, "%.1f", r)}, " +
                    "R_eff=${String.format(Locale.US, "%.1f", rEff)}, " +
                    "BG=${String.format(Locale.US, "%.0f", z)}, " +
                    "predBG=${String.format(Locale.US, "%.0f", xPredEff[0])}, " +
                    "innov=${String.format(Locale.US, "%.1f", innovation)}, " +
                    "|ν|/σ=${String.format(Locale.US, "%.1f", absn)}, " +
                    "qScale=${String.format(Locale.US, "%.1f", qScale)}, " +
                    "P[0]=${String.format(Locale.US, "%.1f", p[0])}, " +
                    "P[3]=${String.format(Locale.US, "%.4f", p[3])}"
            )

            val resultIdx = i - startIdx
            forwardResults[resultIdx] = x[0]
            forwardStates.addFirst(stateBefore)
        }

        // Update learned R from the segment.
        learnedR = r

        // Log segment processing.
        if (segmentNewMeasurements > 0) {
            val segmentOutlierRate =
                segmentOutliers.toDouble() / segmentNewMeasurements
            aapsLogger.debug(
                LTag.GLUCOSE,
                "UKF: Segment processed $segmentNewMeasurements new measurements, " +
                    "$segmentOutliers outliers " +
                    "(${String.format(Locale.US, "%.1f%%", segmentOutlierRate * 100)})"
            )
        }

        // === BACKWARD SMOOTHING (RTS) - within segment only ===
        val smoothedResults = forwardResults.copyOf()
        if (segmentSize >= 3 && forwardStates.isNotEmpty()) {
            val maxSmoothSteps = min(segmentSize - 1, forwardStates.size)
            val xSmooth = doubleArrayOf(forwardResults[0], x[1])

            for (i in 1..maxSmoothSteps) {
                val state = forwardStates[i - 1]
                val c = computeSmootherGain(state.p, state.pPred, state.dt)
                val dx0 = xSmooth[0] - state.xPred[0]
                val dx1 = xSmooth[1] - state.xPred[1]
                xSmooth[0] = forwardResults[i] + c[0] * dx0 + c[1] * dx1
                xSmooth[1] = state.x[1] + c[2] * dx0 + c[3] * dx1
                smoothedResults[i] = xSmooth[0]
            }
        }

        // Apply results to this segment.
        for (i in startIdx..endIdx) {
            val resultIdx = i - startIdx
            data[i].smoothed = max(smoothedResults[resultIdx], 39.0)
            data[i].trendArrow =
                if (i == startIdx) computeTrendArrow(x[1]) else TrendArrow.NONE
        }
    }

    // ============================================================
    // ADAPTIVE R ESTIMATION
    // ============================================================

    /**
     * Track innovation statistics for adaptive R estimation.
     *
     * Stores both normalized innovation squared and raw innovation squared in
     * fixed-size windows for robust variance estimation.
     */
    private fun trackInnovation(innovation: Double, innovationVariance: Double) {
        val normalizedSq = (innovation * innovation) / innovationVariance
        val rawSq = innovation * innovation

        innovations.addFirst(normalizedSq)
        rawInnovationVariance.addFirst(rawSq)

        if (innovations.size > innovationWindow) {
            innovations.removeLast()
        }

        if (rawInnovationVariance.size > innovationWindow) {
            rawInnovationVariance.removeLast()
        }
    }

    /**
     * Adaptive measurement noise estimation.
     *
     * Uses innovation-based adaptive estimation (IAE) with robust trimmed-median
     * statistics on both innovation variance and predicted variance:
     *
     * - Computes a robust estimate of Var(ν) from recent raw innovations.
     * - Computes a robust estimate of P_pred[0] from recent predicted variances.
     * - Derives a target R̂ = Var(ν) - P_pred[0], clamped to [R_MIN, R_MAX].
     * - Updates currentR toward R̂ using asymmetric gains (faster when R must
     *   increase than when it should decrease) and per-step multiplicative caps
     *   to avoid large jumps.
     *
     * Under ideal tuning, E[ν²] ≈ P_pred[0] + R ⇒ E[normalized_innovation²] ≈ 1.0.
     */
    private fun adaptMeasurementNoise(
        currentR: Double,
        innovations: ArrayDeque<Double>,  // Stores ν²/(P[0] + R).
        rawSq: ArrayDeque<Double>         // Stores ν².
    ): Double {
        if (innovations.size < 12 || predVarHistory.isEmpty()) return currentR

        fun trimmedMean(v: List<Double>, trim: Double = 0.20): Double {
            if (v.isEmpty()) return 0.0
            val s = v.sorted()
            val k = (s.size * trim).toInt().coerceAtMost((s.size - 1) / 2)
            val core = s.subList(k, s.size - k)
            return core.average()
        }

        val nSize = innovations.size
        val mRaw = trimmedMean(rawSq.take(nSize))        // Robust Var(ν).
        val pyyMed = trimmedMean(predVarHistory.take(nSize)) // Robust P_pred[0].

        // Robust, decoupled target.
        val rHatRaw = (mRaw - pyyMed).coerceAtLeast(rMin) // Ensure positivity.
        val rHat = rHatRaw.coerceIn(rMin, rMax)

        // Asymmetric gains and gentle EMA step.
        val goingUp = rHat > currentR
        val kup = 0.18
        val kdn = 0.12 //MP increased from 0.10
        val k = if (goingUp) kup else kdn
        val step = currentR + k * (rHat - currentR)

        // Per-sample multiplicative clamp to avoid jumps.
        val upCap = if (goingUp) 1.20 else 1.00
        val dnCap = if (goingUp) 1.00 else 0.90
        val clamped = step
            .coerceIn(currentR * dnCap, currentR * upCap)
            .coerceIn(rMin, rMax)

        // Final smoothing to prevent ping-pong while keeping agility.
        val eta = 0.25
        return (1.0 - eta) * currentR + eta * clamped
    }

    // ============================================================
    // TREND ARROW COMPUTATION
    // ============================================================

    /**
     * Compute trend arrow from glucose rate of change.
     *
     * @param rate glucose rate in mg/dL/min.
     * @return corresponding trend arrow.
     */
    private fun computeTrendArrow(rate: Double): TrendArrow {
        return when {
            rate > 2.0  -> TrendArrow.DOUBLE_UP
            rate > 1.0  -> TrendArrow.SINGLE_UP
            rate > 0.5  -> TrendArrow.FORTY_FIVE_UP
            rate < -2.0 -> TrendArrow.DOUBLE_DOWN
            rate < -1.0 -> TrendArrow.SINGLE_DOWN
            rate < -0.5 -> TrendArrow.FORTY_FIVE_DOWN
            else        -> TrendArrow.FLAT
        }
    }

    // ============================================================
    // UKF CORE FUNCTIONS
    // ============================================================

    /**
     * Compute Rauch–Tung–Striebel (RTS) smoother gain.
     *
     * The smoother gain C maps forward-filtered estimates to backward-smoothed estimates:
     * C = P · Fᵀ · P_pred⁻¹
     *
     * Where F is the state transition Jacobian:
     * F = [[1, dt], [0, damping]]
     *
     * @param p forward-filtered covariance (2x2).
     * @param pPred one-step-ahead predicted covariance (2x2).
     * @param dt time step (minutes).
     * @return smoother gain matrix C (2x2 in row-major).
     */
    private fun computeSmootherGain(
        p: DoubleArray,
        pPred: DoubleArray,
        dt: Double
    ): DoubleArray {
        // F = [[1, dt],
        //      [0, exp(-dt/τ)]].
        val damp = rateDamp(dt)

        // Compute P · Fᵀ.
        val pfT00 = p[0] + p[1] * dt
        val pfT01 = p[1] * damp
        val pfT10 = p[2] + p[3] * dt
        val pfT11 = p[3] * damp

        // Invert PPred (2x2).
        val det = pPred[0] * pPred[3] - pPred[1] * pPred[2]
        if (abs(det) < 1e-10) return doubleArrayOf(0.0, 0.0, 0.0, 0.0)

        val inv00 = pPred[3] / det
        val inv01 = -pPred[1] / det
        val inv10 = -pPred[2] / det
        val inv11 = pPred[0] / det

        // C = P · Fᵀ · PPred^{-1}.
        return doubleArrayOf(
            pfT00 * inv00 + pfT01 * inv10,
            pfT00 * inv01 + pfT01 * inv11,
            pfT10 * inv00 + pfT11 * inv10,
            pfT10 * inv01 + pfT11 * inv11
        )
    }

    /**
     * UKF prediction step.
     *
     * Propagates state and covariance through the process model using the unscented transform:
     * 1. Generate sigma points from current state.
     * 2. Propagate each sigma point through process model f(x) = [G + Ġ·dt, Ġ·damping].
     * 3. Compute predicted mean and covariance from transformed sigma points.
     * 4. Add fixed process noise Q (scaled linearly with time).
     *
     * @param x current state [glucose, rate].
     * @param p current covariance (2x2 in row-major).
     * @param q fixed process noise covariance (2x2 in row-major).
     * @param dt time step in minutes.
     * @return pair of (predicted state, predicted covariance).
     */
    private fun predict(
        x: DoubleArray,
        p: DoubleArray,
        q: DoubleArray,
        dt: Double
    ): Pair<DoubleArray, DoubleArray> {
        // 1) Sigma points from current state.
        val sigmaPoints = generateSigmaPoints(x, p)

        // 2) Propagate through process model with dt-based rate damping.
        val sigmaPointsPred = Array(2 * n + 1) { DoubleArray(n) }
        val damp = rateDamp(dt)
        for (i in 0 until (2 * n + 1)) {
            // Glucose: G_{t+1} = G_t + Ġ_t · dt.
            sigmaPointsPred[i][0] = sigmaPoints[i][0] + sigmaPoints[i][1] * dt
            // Rate: Ġ_{t+1} = Ġ_t · exp(-dt/τ).
            sigmaPointsPred[i][1] = sigmaPoints[i][1] * damp
        }

        // 3) Predicted mean.
        val xPred = DoubleArray(n)
        for (i in 0 until (2 * n + 1)) {
            xPred[0] += wm[i] * sigmaPointsPred[i][0]
            xPred[1] += wm[i] * sigmaPointsPred[i][1]
        }

        // 4) Predicted covariance.
        val pPred = DoubleArray(4)
        for (i in 0 until (2 * n + 1)) {
            val dx0 = sigmaPointsPred[i][0] - xPred[0]
            val dx1 = sigmaPointsPred[i][1] - xPred[1]
            pPred[0] += wc[i] * dx0 * dx0
            pPred[1] += wc[i] * dx0 * dx1
            pPred[2] += wc[i] * dx1 * dx0
            pPred[3] += wc[i] * dx1 * dx1
        }

        // 5) Add process noise scaled linearly with time (as in original).
        val qScale = dt / 5.0
        pPred[0] += q[0] * qScale
        pPred[3] += q[3] * qScale

        // 6) Ensure positive definiteness.
        pPred[0] = max(pPred[0], 0.1)
        pPred[3] = max(pPred[3], 0.001)

        return Pair(xPred, pPred)
    }

    /**
     * UKF update step.
     *
     * Updates state and covariance using a new measurement:
     * 1. Generate sigma points from predicted state.
     * 2. Transform sigma points through measurement model h(x) = G.
     * 3. Compute innovation (measurement - prediction).
     * 4. Compute Kalman gain.
     * 5. Update state and covariance.
     *
     * @param xPred predicted state [glucose, rate].
     * @param pPred predicted covariance (2x2 in row-major).
     * @param z measurement (glucose reading in mg/dL).
     * @param r adaptive measurement noise variance.
     * @param x output: updated state (modified in place).
     * @param p output: updated covariance (modified in place).
     */
    private fun update(
        xPred: DoubleArray,
        pPred: DoubleArray,
        z: Double,
        r: Double,
        x: DoubleArray,
        p: DoubleArray
    ) {
        // Generate sigma points from predicted state.
        val sigmaPoints = generateSigmaPoints(xPred, pPred)
        val zSigma = DoubleArray(2 * n + 1)

        // Transform sigma points through measurement model (h(x) = glucose).
        for (i in 0 until 2 * n + 1) {
            zSigma[i] = sigmaPoints[i][0]
        }

        // Compute predicted measurement: z̄ = Σ W_i^(m) · Z_i.
        var zPred = 0.0
        for (i in 0 until 2 * n + 1) {
            zPred += wm[i] * zSigma[i]
        }

        // Compute innovation covariance: Pzz = Σ W_i^(c) · (Z_i - z̄)² + R.
        var pzz = 0.0
        for (i in 0 until 2 * n + 1) {
            val dz = zSigma[i] - zPred
            pzz += wc[i] * dz * dz
        }
        pzz += r

        // Safety check to prevent division by zero or numerical instability.
        if (pzz < 1e-6) {
            aapsLogger.warn(
                LTag.GLUCOSE,
                "UKF: Innovation covariance too small (Pzz=$pzz), skipping update"
            )
            x[0] = xPred[0]
            x[1] = xPred[1]
            p[0] = pPred[0]
            p[1] = pPred[1]
            p[2] = pPred[2]
            p[3] = pPred[3]
            return
        }

        // Compute cross-covariance: Pxz = Σ W_i^(c) · (χ_i - x̄)(Z_i - z̄).
        val pxz = DoubleArray(n)
        for (i in 0 until 2 * n + 1) {
            val dx0 = sigmaPoints[i][0] - xPred[0]
            val dx1 = sigmaPoints[i][1] - xPred[1]
            val dz = zSigma[i] - zPred
            pxz[0] += wc[i] * dx0 * dz
            pxz[1] += wc[i] * dx1 * dz
        }

        // Compute Kalman gain: K = Pxz / Pzz.
        val k = DoubleArray(n)
        k[0] = pxz[0] / pzz
        k[1] = pxz[1] / pzz

        // Update state: x = x̄ + K · (z - z̄).
        val innovation = z - zPred
        x[0] = xPred[0] + k[0] * innovation
        x[1] = xPred[1] + k[1] * innovation

        // Clamp rate to physiological range.
        x[1] = x[1].coerceIn(-4.0, 4.0)

        // Update covariance: P = P̄ - K · Pzz · Kᵀ.
        p[0] = pPred[0] - k[0] * pzz * k[0]
        p[1] = pPred[1] - k[0] * pzz * k[1]
        p[2] = pPred[2] - k[1] * pzz * k[0]
        p[3] = pPred[3] - k[1] * pzz * k[1]

        // Ensure positive definiteness.
        p[0] = max(p[0], 0.1)
        p[3] = max(p[3], 0.001)
    }

    /**
     * Generate sigma points using Merwe's scaled formulation.
     *
     * Creates 2n+1 sigma points around mean x with spread determined by covariance P:
     * - χ₀ = x (center point).
     * - χᵢ = x + γ·sqrt(P)_i for i = 1..n.
     * - χᵢ = x - γ·sqrt(P)_{i-n} for i = n+1..2n.
     *
     * Where γ = sqrt(n + λ) and λ is the scaling parameter.
     *
     * @param x mean state [glucose, rate].
     * @param p covariance (2x2 in row-major).
     * @return array of 2n+1 sigma points.
     */
    private fun generateSigmaPoints(
        x: DoubleArray,
        p: DoubleArray
    ): Array<DoubleArray> {
        val sigmaPoints = Array(2 * n + 1) { DoubleArray(n) }
        val sqrtP = matrixSqrt2x2(p)

        // Center sigma point.
        sigmaPoints[0][0] = x[0]
        sigmaPoints[0][1] = x[1]

        // Positive and negative perturbations.
        for (i in 0 until n) {
            sigmaPoints[i + 1][0] = x[0] + gamma * sqrtP[i * 2 + 0]
            sigmaPoints[i + 1][1] = x[1] + gamma * sqrtP[i * 2 + 1]

            sigmaPoints[i + 1 + n][0] = x[0] - gamma * sqrtP[i * 2 + 0]
            sigmaPoints[i + 1 + n][1] = x[1] - gamma * sqrtP[i * 2 + 1]
        }

        return sigmaPoints
    }

    /**
     * Compute matrix square root using Cholesky decomposition for a 2x2 SPD matrix.
     *
     * For a 2x2 symmetric positive definite matrix P, computes L such that L·Lᵀ = P.
     * Uses analytical Cholesky factorization:
     *
     * L = [[l11, 0],
     *      [l21, l22]]
     *
     * Where:
     * - l11 = sqrt(a)
     * - l21 = b / l11
     * - l22 = sqrt(d - l21²)
     *
     * Includes validation for numerical stability and non-positive-definite matrices.
     *
     * @param p covariance matrix [a, b, c, d] in row-major order.
     * @return lower-triangular Cholesky factor L in column-major order.
     */
    private fun matrixSqrt2x2(p: DoubleArray): DoubleArray {
        val a = p[0]
        val b = (p[1] + p[2]) / 2.0 // Enforce symmetry.
        val d = p[3]

        val l11 = sqrt(max(a, 1e-9))
        val l21 = b / l11
        val discriminant = d - l21 * l21
        if (discriminant < -1e-9) {
            aapsLogger.warn(
                LTag.GLUCOSE,
                "UKF: Non-positive-definite covariance, using fallback"
            )
            return doubleArrayOf(
                sqrt(max(a, 0.1)),
                0.0,
                0.0,
                sqrt(max(d, 0.01))
            )
        }

        val l22 = sqrt(max(discriminant, 1e-9))

        // Return in column-major order for easy extraction.
        return doubleArrayOf(l11, l21, 0.0, l22)
    }

    // ============================================================
    // UTILITY FUNCTIONS
    // ============================================================

    /**
     * Copy raw glucose values to the smoothed field (fallback).
     *
     * Used when insufficient data is available for filtering (< 2 readings) or
     * when the filter fails; ensures smoothed field is always populated.
     */
    private fun copyRawToSmoothed(data: MutableList<InMemoryGlucoseValue>) {
        for (reading in data) {
            reading.smoothed = max(reading.calibratedOrValue, 39.0)
            reading.trendArrow = TrendArrow.NONE
        }
    }
}
