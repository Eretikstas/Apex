package app.aaps.plugins.learner

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.AutoIsfField
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.interfaces.aps.compatibleAutoIsfChange
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.objects.extensions.asAnnouncement
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.time.Instant
import java.time.ZoneId

/**
 * The last days of history as 5 minute steps for the learner: glucose, all insulin given (basal as it ran, boluses and
 * SMB, no priming), meal carbs and hypo carbs apart, and the cannula age.
 *
 * Hypo carbs: an entry of 12 g or less at glucose under 4.5 mmol/L (the family's hypo treatments are 4-6 g); any other
 * carb entry is a meal.
 */
@SingleIn(AppScope::class)
@Inject
class LearnerHistory(
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val iobCobCalculator: IobCobCalculator,
) {

    /**
     * Veto for an offline candidate. Use independently supplied exact loop times, never the 5-minute
     * cards or a list derived by filtering available results. Missing profile data means no evidence.
     * This method neither creates a proposal nor changes any setting.
     */
    suspend fun matchesWeightHistory(
        reference: OapsProfileAutoIsf,
        expectedTimes: List<Long>,
        candidate: AutoIsfField,
        increased: Boolean
    ): Boolean {
        if (expectedTimes.size < 2 || expectedTimes.first() <= 0 ||
            expectedTimes.zipWithNext().any { (a, b) -> b <= a || b - a !in 60_000L..300_000L }) return false
        val rows = persistenceLayer.getApsResults(expectedTimes.first(), expectedTimes.last()).sortedBy { it.date }
        if (rows.size != expectedTimes.size) return false
        val profiles = rows.mapIndexed { i, row ->
            if (row.stoppedEarly || row.algorithm != APSResult.Algorithm.AUTO_ISF || row.date != expectedTimes[i]) return false
            row.oapsProfileAutoIsf ?: return false
        }
        return compatibleAutoIsfChange(reference, profiles, expectedTimes, candidate, increased)
    }

    /** Special days (from, to): their glucose is left out of every card and report (`LearnerMemory.withoutSpecial`). */
    @Volatile var specialDays: List<Pair<Long, Long>> = emptyList()

    /** The history in 5 minute steps, oldest first, with the glucose of special days left out. */
    suspend fun steps(now: Long, days: Int, zone: ZoneId = ZoneId.systemDefault()): List<LearnerStep> =
        LearnerMemory.withoutSpecial(allSteps(now, days, zone), specialDays)

    private suspend fun allSteps(now: Long, days: Int, zone: ZoneId): List<LearnerStep> {
        val step = 300_000L
        val end = now - now % step
        val start = end - days * 86_400_000L
        val bgs = persistenceLayer.getBgReadingsDataFromTimeToTime(start - 600_000L, end, true)
        val boluses = persistenceLayer.getBolusesFromTimeToTime(start, end, true).filter { it.type != BS.Type.PRIMING }
        val carbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(start, end, true)
        val cannulaChanges = persistenceLayer.getTherapyEventDataFromToTime(start - 10 * 86_400_000L, end)
            .filter { it.type == TE.Type.CANNULA_CHANGE }.map { it.timestamp }.sorted()
        val n = ((end - start) / step).toInt()
        val bgAt = DoubleArray(n) { Double.NaN }
        var bi = 0
        for (k in 0 until n) {
            val t = start + k * step
            // The newest reading not later than t and not older than 10 minutes.
            while (bi + 1 < bgs.size && bgs[bi + 1].timestamp <= t) bi++
            if (bgs.isNotEmpty() && bgs[bi].timestamp <= t && t - bgs[bi].timestamp <= 600_000L) bgAt[k] = bgs[bi].value
        }
        val bolusU = DoubleArray(n)
        val smbOnly = DoubleArray(n)
        boluses.forEach { b ->
            ((b.timestamp - start) / step).toInt().takeIf { it in 0 until n }?.let {
                bolusU[it] += b.amount
                if (b.type == BS.Type.SMB) smbOnly[it] += b.amount
            }
        }
        val mealG = DoubleArray(n)
        val hypoG = DoubleArray(n)
        carbs.forEach { c ->
            val k = ((c.timestamp - start) / step).toInt()
            if (k !in 0 until n || c.amount <= 0) return@forEach
            val bg = bgAt[k]
            if (c.amount <= HYPO_MAX_G && !bg.isNaN() && bg < HYPO_BG_MGDL) hypoG[k] += c.amount else mealG[k] += c.amount
        }
        val out = ArrayList<LearnerStep>(n)
        // The profile is read again every hour and at each profile switch start or end, so a switch inside
        // an hour (percentage, time shift, a new profile) is in the steps from its own 5 minutes on.
        val switchTimes = runCatching { persistenceLayer.getEffectiveProfileSwitchesFromTimeToTime(start, end, true) }.getOrDefault(emptyList())
            .flatMap { eps -> listOfNotNull(eps.timestamp, (eps.timestamp + eps.originalDuration).takeIf { eps.originalDuration > 0 }) }
            .filter { it in start..end }.sorted()
        var nextSwitch = 0
        var hourProfileTime = -1L
        var profile = profileFunction.getProfile(start)
        for (k in 0 until n) {
            val t = start + k * step
            val hourStart = t - t % 3_600_000L
            var switched = false
            while (nextSwitch < switchTimes.size && switchTimes[nextSwitch] <= t) {
                switched = true
                nextSwitch++
            }
            if (hourStart != hourProfileTime || switched) {
                profile = profileFunction.getProfile(t) ?: profile
                hourProfileTime = hourStart
            }
            val rate = profile?.let { p ->
                runCatching { iobCobCalculator.getBasalData(p, t) }.getOrNull()?.let { if (it.isTempBasalRunning) it.tempBasalAbsolute else it.basal }
            } ?: 0.0
            val z = Instant.ofEpochMilli(t).atZone(zone)
            val lastChange = cannulaChanges.lastOrNull { it <= t }
            out += LearnerStep(
                time = t, hour = z.hour, minute = z.minute,
                bgMgdl = bgAt[k].takeIf { !it.isNaN() },
                insulinU = rate * 5.0 / 60.0 + bolusU[k],
                mealG = mealG[k], hypoG = hypoG[k],
                cannulaAgeH = lastChange?.let { (t - it) / 3_600_000.0 },
                smbU = smbOnly[k], bolusU = bolusU[k] - smbOnly[k],
                icG = profile?.let { p -> runCatching { p.getIc(t) }.getOrNull() },
                isfMgdl = profile?.let { p -> runCatching { p.getIsfMgdlTimeFromMidnight(z.toLocalTime().toSecondOfDay()) }.getOrNull() },
                profileBasalU = profile?.let { p -> runCatching { p.getBasal(t) }.getOrNull() },
                peakMin = profile?.iCfg?.insulinPeakTime?.takeIf { it > 0 }?.let { it / 60_000.0 },
                diaH = profile?.iCfg?.insulinEndTime?.takeIf { it > 0 }?.let { it / 3_600_000.0 }
            )
        }
        return out
    }

    /** Time and reason text of the loop runs of the last [days] days (for the protection report). */
    suspend fun apsReasons(now: Long, days: Int): List<Pair<Long, String>> = apsRuns(now, days, predictions = false).map { it.time to it.reason }

    /** The loop runs of the last [days] days: what they asked for, and (with [predictions]) the glucose they predicted. */
    suspend fun apsRuns(now: Long, days: Int, predictions: Boolean = true): List<ApsRun> =
        persistenceLayer.getApsResults(now - days * 86_400_000L, now).map { r ->
            ApsRun(
                time = r.date,
                reason = r.reason,
                smbU = r.smb,
                tempRequested = r.isTempBasalRequested,
                rate = r.rate,
                durationMin = r.duration,
                variableSensMgdl = r.variableSens?.takeIf { it.isFinite() && it > 0.0 },
                predicted30Mgdl = if (predictions) runCatching { PredictionErrorEngine.predicted30(r.date, r.predictionsAsGv.map { it.timestamp to it.value }) }.getOrNull() else null
            )
        }

    /**
     * The loop runs of the last [days] days for the real ISF card: the ISF each used, its temp rate and its AutoISF
     * factors (matched by time).
     */
    suspend fun isfRuns(now: Long, days: Int): List<IsfRun> {
        val start = now - days * 86_400_000L
        val factors = persistenceLayer.getAutoIsfFactors(start, now).associate { it.timestamp to it.factors }
        return apsRuns(now, days, predictions = false).map { r ->
            val f = factors[r.time]
            IsfRun(r.time, r.variableSensMgdl, r.rate.takeIf { r.tempRequested }, f?.bgIsf, f?.acceIsf, f?.ppIsf, f?.duraIsf)
        }
    }

    /** Boluses (no priming) and temp basals of the last [days] days, as the pump history holds them. */
    suspend fun deliveries(now: Long, days: Int): Pair<List<BolusRecord>, List<TbrRecord>> {
        val start = now - days * 86_400_000L
        val boluses = persistenceLayer.getBolusesFromTimeToTime(start, now, true).filter { it.type != BS.Type.PRIMING }
            .map { BolusRecord(it.timestamp, it.amount, it.type == BS.Type.SMB, pumpConfirmed = it.ids.pumpId != null, nsSynced = it.ids.nightscoutId != null) }
        val tbrs = persistenceLayer.getTemporaryBasalsStartingFromTimeToTime(start - 3_600_000L, now, true)
            .map { TbrRecord(it.timestamp, it.duration, it.rate, it.isAbsolute) }
        return boluses to tbrs
    }

    /**
     * For the split bolus: the newest SMOOTHED glucose of the last 15 minutes (the value the loop uses) and its change
     * over the last 15 minutes, both mg/dL, or nulls.
     */
    fun smoothedNow(now: Long): Pair<Double?, Double?> {
        val v = iobCobCalculator.ads.getStatusDataCopy().orEmpty().filter { it.timestamp <= now }.sortedBy { it.timestamp }
        val newest = v.lastOrNull()?.takeIf { now - it.timestamp <= 900_000L } ?: return Pair(null, null)
        val old = v.lastOrNull { newest.timestamp - it.timestamp in 840_000L..1_080_000L }
        return Pair(newest.recalculated, old?.let { newest.recalculated - it.recalculated })
    }

    /**
     * For the fast rise rule: the change of the newest smoothed glucose over the last 5 minutes and over the 5 minutes
     * before that, mg/dL, or null when a value is missing.
     */
    fun smoothedSteps5(now: Long): Pair<Double, Double>? {
        val v = iobCobCalculator.ads.getStatusDataCopy().orEmpty().filter { it.timestamp <= now }.sortedBy { it.timestamp }
        val a = v.lastOrNull()?.takeIf { now - it.timestamp <= 600_000L } ?: return null
        val b = v.lastOrNull { a.timestamp - it.timestamp in 240_000L..360_000L } ?: return null
        val c = v.lastOrNull { b.timestamp - it.timestamp in 240_000L..360_000L } ?: return null
        return Pair(a.recalculated - b.recalculated, b.recalculated - c.recalculated)
    }

    /** Every bolus (SMB and by hand, no priming) from [from] to [now] as (time, units). */
    suspend fun bolusesSince(from: Long, now: Long): List<Pair<Long, Double>> =
        persistenceLayer.getBolusesFromTimeToTime(from, now, true).filter { it.type != BS.Type.PRIMING }.map { it.timestamp to it.amount }

    /** True when a sensor value under 3.9 mmol/L lies in the last [minutes] minutes. */
    suspend fun lowInLast(now: Long, minutes: Int): Boolean =
        persistenceLayer.getBgReadingsDataFromTimeToTime(now - minutes * 60_000L, now, true).any { it.value in 1.0..<LOW_MGDL }

    /** The sensor values from [from] to [to] as (time, mg/dL). */
    suspend fun glucoseBetween(from: Long, to: Long): List<Pair<Long, Double>> =
        persistenceLayer.getBgReadingsDataFromTimeToTime(from, to, true).filter { it.value > 0 }.map { it.timestamp to it.value }

    /** The newest therapy event of [type] in the last 10 days, or null. */
    suspend fun lastEvent(now: Long, type: TE.Type): Long? =
        persistenceLayer.getTherapyEventDataFromToTime(now - 10 * 86_400_000L, now).filter { it.type == type }.maxOfOrNull { it.timestamp }

    /** Carb entries of the last 30 minutes with the sensor glucose at each (the newest value up to 10 minutes before it). */
    suspend fun recentCarbs(now: Long): List<MealEntry> {
        val from = now - LowMealHintEngine.SHOW_MS
        val bgs = persistenceLayer.getBgReadingsDataFromTimeToTime(from - 600_000L, now, true)
        return persistenceLayer.getCarbsFromTimeToTimeExpanded(from, now, true).filter { it.amount > 0 }.map { c ->
            val before = bgs.lastOrNull { it.timestamp <= c.timestamp && c.timestamp - it.timestamp <= 600_000L }
            MealEntry(c.timestamp, c.amount, before?.value)
        }
    }

    /** Whether a sensor reading under [mgdl] came from [from] to [to]. */
    suspend fun lowBetween(from: Long, to: Long, mgdl: Double): Boolean =
        persistenceLayer.getBgReadingsDataFromTimeToTime(from, to, true).any { it.value in 1.0..<mgdl }

    /**
     * Writes [text] as an announcement (a therapy event that AAPS uploads to Nightscout like any other), so the family
     * sees the hint on the iPhone. Only text: no treatment, no insulin, no carbs.
     */
    suspend fun announce(text: String, now: Long) {
        persistenceLayer.insertPumpTherapyEventIfNewByTimestamp(
            therapyEvent = TE.asAnnouncement(text).also { it.timestamp = now },
            timestamp = now,
            action = Action.TREATMENT,
            source = Sources.Announcement,
            note = text,
            listValues = listOf()
        )
    }

    /** The local hour of [time]. */
    fun hourOf(time: Long): Int = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).hour

    /** The bolus insulin still active now (no basal part, never below 0). */
    suspend fun bolusIob(): Double = iobCobCalculator.calculateIobFromBolus().iob.coerceAtLeast(0.0)

    private companion object {

        const val LOW_MGDL = 70.0
        const val HYPO_MAX_G = 12.0
        const val HYPO_BG_MGDL = 81.0
    }
}
