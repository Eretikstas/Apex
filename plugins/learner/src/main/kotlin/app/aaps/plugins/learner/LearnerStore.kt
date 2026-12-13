package app.aaps.plugins.learner

import app.aaps.core.keys.interfaces.Preferences
import org.json.JSONArray
import org.json.JSONObject

/** A basal proposal waiting for the user: the profile it is for, when it was made, and the hours that change. */
data class BasalProposal(val profileName: String, val madeAt: Long, val changes: List<BasalChange>)

/** A proposal of the percentage card: the profile percentage now, the one proposed, and what the card saw. */
data class PctProposal(val from: Int, val to: Int, val madeAt: Long, val highPct: Double, val lowPct: Double)

/** A proposal for the AutoISF weight dura: the weight now, the weight proposed, and what the card saw. */
data class DuraProposal(val from: Double, val to: Double, val madeAt: Long, val flatHighPct: Double, val lowPct: Double)

/** What a journal entry changed. */
enum class JournalKind { BASAL, PCT, DURA, PEAK_DIA, AIMI_BASAL_SWITCH, PEAK_DIA_SWITCH, CR }

/**
 * One change the learner made (or a switch the user moved on its screen), with the values before and after, so it can be
 * undone. [from] / [to]: BASAL "hour=U/h;...", PCT "%", DURA weight, PEAK_DIA "peak min|DIA h", switches "on" / "off".
 */
data class JournalEntry(
    val at: Long,
    val kind: JournalKind,
    val from: String,
    val to: String,
    val profileName: String = "",
    val undone: Boolean = false,
)

/**
 * The learner's memory: the state of the basal card, when the last card ran, and a proposal waiting for an answer. One
 * document under [LearnerStringNonKey.State].
 */
class LearnerStore(private val preferences: Preferences) {

    // One document: a read-modify-write from two threads (the card and a button) must not lose a field.
    private val lock = Any()

    private fun read(): JSONObject = synchronized(lock) {
        runCatching { JSONObject(preferences.get(LearnerStringNonKey.State)) }.getOrElse { JSONObject() }
    }

    private fun edit(block: JSONObject.() -> Unit) = synchronized(lock) {
        val o = read()
        o.block()
        preferences.put(LearnerStringNonKey.State, o.toString())
    }

    var lastCardAt: Long
        get() = read().optLong(KEY_LAST_CARD, 0L)
        set(value) = edit { put(KEY_LAST_CARD, value) }

    var cardState: BasalCardState
        get() {
            val dir = read().optString(KEY_DIR).ifEmpty { null }?.split(',')?.mapNotNull { it.toIntOrNull() }
            val cnt = read().optString(KEY_COUNT).ifEmpty { null }?.split(',')?.mapNotNull { it.toIntOrNull() }
            return if (dir?.size == 24 && cnt?.size == 24) BasalCardState(dir.toIntArray(), cnt.toIntArray()) else BasalCardState()
        }
        set(value) = edit {
            put(KEY_DIR, value.lastDir.joinToString(","))
            put(KEY_COUNT, value.count.joinToString(","))
        }

    var proposal: BasalProposal?
        get() = read().optString(KEY_PROPOSAL).ifEmpty { null }?.let { text ->
            runCatching {
                val o = JSONObject(text)
                val a = o.getJSONArray("changes")
                BasalProposal(
                    profileName = o.getString("profile"),
                    madeAt = o.getLong("madeAt"),
                    changes = (0 until a.length()).map { i ->
                        a.getJSONObject(i).let { BasalChange(it.getInt("h"), it.getDouble("from"), it.getDouble("to")) }
                    }
                )
            }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_PROPOSAL)
            else put(
                KEY_PROPOSAL,
                JSONObject()
                    .put("profile", value.profileName)
                    .put("madeAt", value.madeAt)
                    .put("changes", JSONArray().apply {
                        value.changes.forEach { put(JSONObject().put("h", it.hour).put("from", it.from).put("to", it.to)) }
                    })
                    .toString()
            )
        }

    /** When the user last applied a learner proposal (any kind): the next one waits for the 3-4 day evaluation. */
    var lastAppliedAt: Long
        get() = read().optLong(KEY_LAST_APPLIED, 0L)
        set(value) = edit { put(KEY_LAST_APPLIED, value) }

    var duraProposal: DuraProposal?
        get() = read().optJSONObject(KEY_DURA)?.let { o ->
            runCatching { DuraProposal(o.getDouble("from"), o.getDouble("to"), o.getLong("madeAt"), o.getDouble("flat"), o.getDouble("low")) }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_DURA)
            else put(
                KEY_DURA,
                JSONObject().put("from", value.from).put("to", value.to).put("madeAt", value.madeAt).put("flat", value.flatHighPct).put("low", value.lowPct)
            )
        }

    /** The last dura card, for the screen: "flat|low" in percent, empty before the first card. */
    var lastDura: Pair<Double, Double>?
        get() = read().optString(KEY_LAST_DURA).ifEmpty { null }?.split('|')?.takeIf { it.size == 2 }?.let { p ->
            val flat = p[0].toDoubleOrNull()
            val low = p[1].toDoubleOrNull()
            if (flat != null && low != null) Pair(flat, low) else null
        }
        set(value) = edit { if (value == null) remove(KEY_LAST_DURA) else put(KEY_LAST_DURA, "${value.first}|${value.second}") }

    /**
     * The live peak / DIA learner (AIMI mode): where the estimator stopped ([peakMin], [diaH]), its anchor (the curve
     * when live mode started), the curve the profile had after its last write ([profilePeakMin], [profileDiaH]: when the
     * profile differs, the user changed the insulin and everything starts again from it), and the day it last ran.
     */
    var peakDiaLive: PeakDiaLive?
        get() = read().optJSONObject(KEY_PEAK_DIA_LIVE)?.let { o ->
            runCatching {
                PeakDiaLive(
                    o.getDouble("peak"), o.getDouble("dia"), o.getDouble("anchorPeak"), o.getDouble("anchorDia"),
                    o.getDouble("profilePeak"), o.getDouble("profileDia"), o.getLong("day"), o.optLong("appliedAt", 0L)
                )
            }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_PEAK_DIA_LIVE)
            else put(
                KEY_PEAK_DIA_LIVE,
                JSONObject().put("peak", value.peakMin).put("dia", value.diaH).put("anchorPeak", value.anchorPeakMin).put("anchorDia", value.anchorDiaH)
                    .put("profilePeak", value.profilePeakMin).put("profileDia", value.profileDiaH).put("day", value.day).put("appliedAt", value.appliedAt)
            )
        }

    /** The journal of changes, newest last, at most [JOURNAL_MAX] entries. */
    var journal: List<JournalEntry>
        get() = read().optJSONArray(KEY_JOURNAL)?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                runCatching {
                    val o = a.getJSONObject(i)
                    JournalEntry(o.getLong("at"), JournalKind.valueOf(o.getString("kind")), o.getString("from"), o.getString("to"), o.optString("profile", ""), o.optBoolean("undone", false))
                }.getOrNull()
            }
        } ?: emptyList()
        set(value) = edit {
            val a = JSONArray()
            value.takeLast(JOURNAL_MAX).forEach { e ->
                a.put(JSONObject().put("at", e.at).put("kind", e.kind.name).put("from", e.from).put("to", e.to).put("profile", e.profileName).put("undone", e.undone))
            }
            put(KEY_JOURNAL, a)
        }

    fun addJournal(entry: JournalEntry) = synchronized(lock) { journal = journal + entry }

    /** The last peak / DIA card (report only), for the screen. */
    var lastPeakDia: PeakDiaResult?
        get() = read().optJSONObject(KEY_LAST_PEAK_DIA)?.let { o ->
            runCatching {
                PeakDiaResult(
                    o.getDouble("peak"), o.getDouble("dia"), o.getDouble("profilePeak"), o.getDouble("profileDia"),
                    o.getLong("accepted"), o.getInt("clean"), o.getInt("total")
                )
            }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_LAST_PEAK_DIA)
            else put(
                KEY_LAST_PEAK_DIA,
                JSONObject().put("peak", value.peakMin).put("dia", value.diaH).put("profilePeak", value.profilePeakMin)
                    .put("profileDia", value.profileDiaH).put("accepted", value.accepted).put("clean", value.cleanSteps).put("total", value.totalSteps)
            )
        }

    /** The hours of the last card, for the screen: "need|source|windows" per hour. */
    var lastHours: List<HourResult>
        get() = read().optString(KEY_HOURS).ifEmpty { null }?.split(';')?.mapNotNull { row ->
            val p = row.split('|')
            // A broken row (an older format) is dropped, never a crash.
            if (p.size != 5) null
            else runCatching { HourResult(p[0].toInt(), p[1].toDouble(), p[2].toDoubleOrNull(), HourSource.valueOf(p[3]), p[4].toInt()) }.getOrNull()
        } ?: emptyList()
        set(value) = edit {
            put(KEY_HOURS, value.joinToString(";") { "${it.hour}|${it.profile}|${it.need ?: ""}|${it.source}|${it.windows}" })
        }

    var pctProposal: PctProposal?
        get() = read().optJSONObject(KEY_PCT)?.let { o ->
            runCatching { PctProposal(o.getInt("from"), o.getInt("to"), o.getLong("madeAt"), o.getDouble("high"), o.getDouble("low")) }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_PCT)
            else put(KEY_PCT, JSONObject().put("from", value.from).put("to", value.to).put("madeAt", value.madeAt).put("high", value.highPct).put("low", value.lowPct))
        }

    /** The last percentage card: highs, lows (percent) and whether it hinted at trying more than 100 %. */
    var lastPct: Triple<Double, Double, Boolean>?
        get() = read().optJSONObject(KEY_LAST_PCT)?.let { o ->
            runCatching { Triple(o.getDouble("high"), o.getDouble("low"), o.getBoolean("hint")) }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_LAST_PCT)
            else put(KEY_LAST_PCT, JSONObject().put("high", value.first).put("low", value.second).put("hint", value.third))
        }

    /** The day (epoch day, local) the percentage card last ran, and when a percentage from it was last applied. */
    var lastPctDay: Long
        get() = read().optLong(KEY_PCT_DAY, -1L)
        set(value) = edit { put(KEY_PCT_DAY, value) }

    var lastPctAppliedAt: Long
        get() = read().optLong(KEY_PCT_APPLIED, 0L)
        set(value) = edit { put(KEY_PCT_APPLIED, value) }

    /** Time of the change whose "worse" audit was already notified (once per change). */
    var auditNotifiedAt: Long
        get() = read().optLong(KEY_AUDIT_NOTIFIED, 0L)
        set(value) = edit { put(KEY_AUDIT_NOTIFIED, value) }

    /** When a dynamic CR multiplier last moved (`DynamicCrEngine.GAP_MS` between moves). */
    var crLiveChangedAt: Long
        get() = read().optLong(KEY_CR_LIVE_CHANGED, 0L)
        set(value) = edit { put(KEY_CR_LIVE_CHANGED, value) }

    /** When the dynamic CR multipliers were last worked out (every `LearnerPlugin.DYNAMIC_CR_EVERY_MS`). */
    var crLiveUpdatedAt: Long
        get() = read().optLong(KEY_CR_LIVE_UPDATED, 0L)
        set(value) = edit { put(KEY_CR_LIVE_UPDATED, value) }

    /** A waiting CR proposal (the CR card). */
    var crProposal: CrProposal?
        get() = read().optJSONObject(KEY_CR)?.let { o ->
            runCatching {
                CrProposal(
                    o.getString("profile"), o.getLong("madeAt"), CrSlot.valueOf(o.getString("slot")),
                    o.getString("changes").split(';').map { c -> c.split('|').let { BasalChange(it[0].toInt(), it[1].toDouble(), it[2].toDouble()) } },
                    o.getInt("meals"), o.getDouble("real"), o.getDouble("used")
                )
            }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_CR)
            else put(
                KEY_CR, JSONObject().put("profile", value.profileName).put("madeAt", value.madeAt).put("slot", value.slot.name)
                    .put("changes", value.changes.joinToString(";") { "${it.hour}|${it.from}|${it.to}" })
                    .put("meals", value.meals).put("real", value.realCr).put("used", value.usedCr)
            )
        }

    /** The split bolus may be used (the user's switch, asked before it is turned on). Off by default. */
    var splitOn: Boolean
        get() = read().optBoolean(KEY_SPLIT_ON, false)
        set(value) = edit { put(KEY_SPLIT_ON, value) }

    /** The fast rise rule of the split bolus (asked before it is turned on). Off by default. */
    var splitFastOn: Boolean
        get() = read().optBoolean(KEY_SPLIT_FAST_ON, false)
        set(value) = edit { put(KEY_SPLIT_FAST_ON, value) }

    /** A split meal waiting for its rest. */
    var splitPlan: SplitPlan?
        get() = read().optJSONObject(KEY_SPLIT)?.let { o ->
            runCatching {
                SplitPlan(
                    o.getLong("at"), MealType.valueOf(o.getString("type")), o.getDouble("total"), o.getDouble("first"), o.optDouble("carbs", 0.0),
                    warnAt = if (o.has("warnAt")) o.getLong("warnAt") else null, warnU = o.optDouble("warnU", 0.0),
                    earlyU = o.optDouble("earlyU", 0.0)
                )
            }.getOrNull()
        }
        set(value) = edit {
            if (value == null) remove(KEY_SPLIT)
            else put(
                KEY_SPLIT, JSONObject().put("at", value.madeAt).put("type", value.type.name).put("total", value.totalU).put("first", value.firstU).put("carbs", value.carbsG)
                    .apply { value.warnAt?.let { put("warnAt", it) } }.put("warnU", value.warnU).put("earlyU", value.earlyU)
            )
        }

    /** The split meals of the last 60 days, oldest first (for the report). */
    var splitMeals: List<SplitMeal>
        get() = read().optJSONArray(KEY_SPLIT_MEALS)?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                runCatching {
                    val o = a.getJSONObject(i)
                    SplitMeal(
                        o.getLong("at"), MealType.valueOf(o.getString("type")), o.getDouble("carbs"), o.getDouble("total"), o.getDouble("first"),
                        o.optDouble("rest", 0.0), if (o.has("restAt")) o.getLong("restAt") else null, SplitEnd.valueOf(o.getString("end")),
                        if (o.has("fallAt")) o.getLong("fallAt") else null
                    )
                }.getOrNull()
            }
        }.orEmpty()
        set(value) = edit {
            put(KEY_SPLIT_MEALS, JSONArray().apply {
                value.forEach { m ->
                    put(
                        JSONObject().put("at", m.madeAt).put("type", m.type.name).put("carbs", m.carbsG).put("total", m.totalU).put("first", m.firstU)
                            .put("rest", m.restU).put("end", m.end.name).apply {
                                m.restAt?.let { put("restAt", it) }
                                m.fallWarnedAt?.let { put("fallAt", it) }
                            }
                    )
                }
            })
        }

    /** The advisors' switches (text only). On by default: the user asked for them (13.12). */
    var lowPredOn: Boolean
        get() = read().optBoolean(KEY_LOW_PRED_ON, true)
        set(value) = edit { put(KEY_LOW_PRED_ON, value) }
    var lowMealOn: Boolean
        get() = read().optBoolean(KEY_LOW_MEAL_ON, true)
        set(value) = edit { put(KEY_LOW_MEAL_ON, value) }
    var sensorHintOn: Boolean
        get() = read().optBoolean(KEY_SENSOR_ON, true)
        set(value) = edit { put(KEY_SENSOR_ON, value) }
    var cannulaHintOn: Boolean
        get() = read().optBoolean(KEY_CANNULA_ON, true)
        set(value) = edit { put(KEY_CANNULA_ON, value) }

    /** Important hints are also written to Nightscout as announcements (user 13.12: on). */
    var nsHintsOn: Boolean
        get() = read().optBoolean(KEY_NS_ON, true)
        set(value) = edit { put(KEY_NS_ON, value) }

    /** When each kind of hint was last sent to Nightscout. */
    var nsHintsSent: Map<String, Long>
        get() = read().optJSONObject(KEY_NS_SENT)?.let { o -> o.keys().asSequence().associateWith { o.getLong(it) } }.orEmpty()
        set(value) = edit { put(KEY_NS_SENT, JSONObject().apply { value.forEach { (k, v) -> put(k, v) } }) }

    /** Special days (illness, cannula failure, party): (from, to), the last 60 days. */
    var specialDays: List<Pair<Long, Long>>
        get() = read().optString(KEY_SPECIAL).ifEmpty { null }?.split(';')?.mapNotNull { e ->
            e.split('|').takeIf { it.size == 2 }?.let { p -> p[0].toLongOrNull()?.let { a -> p[1].toLongOrNull()?.let { b -> a to b } } }
        }.orEmpty()
        set(value) = edit { put(KEY_SPECIAL, value.joinToString(";") { "${it.first}|${it.second}" }) }

    /** Kinds of change (`JournalKind` name) the change audit judged worse, with when. */
    var failedKinds: Map<String, Long>
        get() = read().optJSONObject(KEY_FAILED)?.let { o -> o.keys().asSequence().associateWith { o.getLong(it) } }.orEmpty()
        set(value) = edit { put(KEY_FAILED, JSONObject().apply { value.forEach { (k, v) -> put(k, v) } }) }

    /** The low forecast's learned margin, mg/dL. */
    var lowPredMargin: Double
        get() = read().optDouble(KEY_LOW_PRED_MARGIN, 0.0)
        set(value) = edit { put(KEY_LOW_PRED_MARGIN, value) }

    /** The low warnings given, oldest first: "time|1/0/-" (true low, false, not checked yet). */
    var lowWarnings: List<LowWarning>
        get() = read().optString(KEY_LOW_WARNINGS).ifEmpty { null }?.split(';')?.mapNotNull { e ->
            val p = e.split('|')
            p.getOrNull(0)?.toLongOrNull()?.let { LowWarning(it, when (p.getOrNull(1)) { "1" -> true; "0" -> false; else -> null }) }
        }.orEmpty()
        set(value) = edit {
            put(KEY_LOW_WARNINGS, value.takeLast(LowPredictEngine.KEEP).joinToString(";") { "${it.at}|${when (it.trueLow) { true -> "1"; false -> "0"; null -> "-" }}" })
        }

    private companion object {

        const val KEY_CR = "cr_proposal"
        const val KEY_LAST_CARD = "last_card_at"
        const val KEY_DIR = "card_dir"
        const val KEY_COUNT = "card_count"
        const val KEY_PROPOSAL = "basal_proposal"
        const val KEY_HOURS = "last_hours"
        const val KEY_LAST_APPLIED = "last_applied_at"
        const val KEY_DURA = "dura_proposal"
        const val KEY_LAST_DURA = "last_dura"
        const val KEY_LAST_PEAK_DIA = "last_peak_dia"
        const val KEY_PEAK_DIA_LIVE = "peak_dia_live"
        const val KEY_JOURNAL = "journal"
        const val JOURNAL_MAX = 40
        const val KEY_PCT = "pct_proposal"
        const val KEY_LAST_PCT = "last_pct"
        const val KEY_PCT_DAY = "pct_day"
        const val KEY_PCT_APPLIED = "pct_applied_at"
        const val KEY_AUDIT_NOTIFIED = "audit_notified_at"
        const val KEY_CR_LIVE_CHANGED = "cr_live_changed_at"
        const val KEY_CR_LIVE_UPDATED = "cr_live_updated_at"
        const val KEY_SPLIT_ON = "split_on"
        const val KEY_SPLIT_FAST_ON = "split_fast_on"
        const val KEY_SPLIT = "split_plan"
        const val KEY_SPLIT_MEALS = "split_meals"
        const val KEY_LOW_PRED_ON = "low_pred_on"
        const val KEY_LOW_MEAL_ON = "low_meal_on"
        const val KEY_SENSOR_ON = "sensor_hint_on"
        const val KEY_CANNULA_ON = "cannula_hint_on"
        const val KEY_LOW_PRED_MARGIN = "low_pred_margin"
        const val KEY_LOW_WARNINGS = "low_warnings"
        const val KEY_NS_ON = "ns_hints_on"
        const val KEY_NS_SENT = "ns_hints_sent"
        const val KEY_SPECIAL = "special_days"
        const val KEY_FAILED = "failed_kinds"
    }
}
