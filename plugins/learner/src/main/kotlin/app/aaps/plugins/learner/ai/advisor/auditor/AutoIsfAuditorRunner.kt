package app.aaps.plugins.learner.ai.advisor.auditor

import app.aaps.core.data.model.BS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.learner.ai.model.DecisionResult
import app.aaps.plugins.learner.ai.utils.AimiStorage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.max

/**
 * Our port: runs the AIMI auditor ([AuditorOrchestrator]) on AutoISF.
 *
 * In AIMI the auditor runs inside the loop. AutoISF is in another module, so here it runs right after each AutoISF
 * run, on that run's result (`Loop.lastRun.request`), and its answer is written for the NEXT run:
 * - SMB and temp basal factors (`DoubleNonKey.LearnerAuditorSmbFactor`, `LearnerAuditorTbrFactor`, time in
 *   `LongNonKey.LearnerAuditorAt`). They are 1.0 or lower: AutoISF only lowers with them;
 * - the ISF factor of the profile check, judged again on every run by [AuditorProfileFactorGate]
 *   (`DoubleNonKey.LearnerAuditorIsfFactor`, time in `LongNonKey.LearnerAuditorIsfAt`). AutoISF uses it only when the
 *   user allowed it, and checks the "more insulin" side once more itself.
 *
 * Each run is written to the auditor journal (`AIMI/auditor_journal.jsonl` in the app folder).
 *
 * Differences to AIMI: no meal modes, autodrive, cycle or Harmonia inputs (AutoISF has none); the target factor of the
 * profile check is only logged, never used; the profile check is asked only while the ISF switch is on (AIMI asks
 * also with it off, as a shadow), so no AI calls are paid for an answer that is not used.
 */
@SingleIn(AppScope::class)
@Inject
class AutoIsfAuditorRunner(
    private val loop: Loop,
    private val prefs: Preferences,
    private val orchestrator: AuditorOrchestrator,
    private val profileFunction: ProfileFunction,
    private val persistenceLayer: PersistenceLayer,
    private val storage: AimiStorage,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
) {

    private val ring = AuditorTickRing()
    private var lastSeenRun = 0L

    /** Call often (each minute is fine). It does something only once per new AutoISF run. */
    suspend fun tick() {
        val run = loop.lastRun ?: return
        val request = run.request ?: return
        if (run.lastAPSRun == lastSeenRun) return
        lastSeenRun = run.lastAPSRun
        if (!prefs.get(BooleanKey.AimiAuditorEnabled)) {
            AuditorProfileFactorCache.clear()
            writeDoses(1.0, 1.0, 0L)
            prefs.put(LongNonKey.LearnerAuditorIsfAt, 0L)
            return
        }
        audit(request)
    }

    private suspend fun audit(request: APSResult) {
        val profile = request.oapsProfileAutoIsf ?: return
        val glucoseStatus = request.glucoseStatus ?: return
        val iob = request.iob ?: return
        val now = dateUtil.now()
        val insulinPeakMin = profileFunction.getProfile()?.iCfg?.peak ?: DEFAULT_PEAK_MIN
        val keyOn = prefs.get(BooleanKey.AimiAuditorProfileFactors)

        val minPredBg = request.predictionsAsGv.minOfOrNull { it.value }
        val hypoThreshold = hypoThresholdMgdl(profile.min_bg, profile.lgsThreshold)
        val minBg75m = minBgSince(now - MIN_BG_LOOKBACK_MS, now)
        val smbProposed = request.smb
        val tbrRate = if (request.isTempBasalRequested && request.duration > 0) request.rate else null
        val tbrDuration = if (tbrRate != null) request.duration else null

        // 1. The ISF factor of the profile check, judged against this run.
        val safety = TickSafety(
            bgMgdl = glucoseStatus.glucose,
            deltaMgdl5m = glucoseStatus.delta,
            shortAvgDeltaMgdl5m = glucoseStatus.shortAvgDelta,
            cgmNoise = glucoseStatus.noise,
            hypoThresholdMgdl = hypoThreshold,
            minPredBgMgdl = minPredBg,
            minPredThresholdMgdl = hypoThreshold,
            minPredFromPreviousTick = false,
            postHypoActive = false,
            minBg75mMgdl = minBg75m,
            exerciseLockout = profile.temptargetSet && profile.target_bg > NORMAL_TARGET_MGDL,
        )
        val isfDecision = AuditorProfileFactorGate.evaluateIsf(AuditorProfileFactorCache.latest(), keyOn, now, safety)
        prefs.put(DoubleNonKey.LearnerAuditorIsfFactor, if (keyOn) isfDecision.effective else 1.0)
        prefs.put(LongNonKey.LearnerAuditorIsfAt, now)

        // 2. This run as the auditor remembers it.
        val fact = AuditorTickFact(
            timestampMs = now,
            bgMgdl = glucoseStatus.glucose,
            deltaMgdl5m = glucoseStatus.delta,
            shortAvgDeltaMgdl5m = glucoseStatus.shortAvgDelta,
            iobU = iob.iob,
            cobG = request.mealData?.mealCOB ?: 0.0,
            profileIsfStaticMgdl = profile.sens,
            dynamicIsfRawMgdl = profile.variable_sens,
            commandIsfRawMgdl = request.variableSens ?: profile.variable_sens,
            commandIsfPreFloorMgdl = null,
            commandFloorMultiplier = null,
            workingIsfRawMgdl = request.variableSens,
            profileTargetMgdl = profile.target_bg,
            tempTargetActive = profile.temptargetSet,
            workingTargetRawMgdl = request.targetBG,
            minPredBgMgdl = minPredBg,
            hypoThresholdMgdl = hypoThreshold,
            runningBasalUph = tbrRate ?: profile.current_basal,
            profileBasalUph = profile.current_basal,
            postHypoActive = false,
            exerciseLockout = safety.exerciseLockout,
            isfFactorApplied = prefs.get(DoubleNonKey.LearnerAuditorIsfFactor),
            targetFactorApplied = 1.0,
        )
        val ticks = ring.snapshot(now) + fact
        ring.record(fact)
        val eventId = "autoisf-$now"
        val factorRequest = if (keyOn) AuditorProfileFactorRequest(
            auditEventId = eventId,
            ticks = ticks,
            mealModeName = null,
            minBg75mMgdl = minBg75m ?: glucoseStatus.glucose,
            cgmNoise = glucoseStatus.noise,
            keyOn = true,
            contextBuiltAtMs = now,
        ) else null

        // 3. The audit itself. Its answer may come now (local sentinel) or later (AI).
        val smb30min = smbSince(now - SMB_LOOKBACK_MS, now)
        orchestrator.auditDecision(
            bg = glucoseStatus.glucose,
            delta = glucoseStatus.delta,
            shortAvgDelta = glucoseStatus.shortAvgDelta,
            longAvgDelta = glucoseStatus.longAvgDelta,
            glucoseStatus = glucoseStatus,
            iob = iob,
            cob = request.mealData?.mealCOB,
            profile = profile,
            insulinPeakMin = insulinPeakMin,
            isfUsed = request.variableSens ?: profile.variable_sens,
            smbProposed = smbProposed,
            tbrRate = tbrRate,
            tbrDuration = tbrDuration,
            intervalMin = profile.SMBInterval.toDouble(),
            maxSMB = profile.current_basal * profile.maxSMBBasalMinutes / 60.0,
            maxSMBHB = profile.current_basal * max(profile.maxSMBBasalMinutes, profile.maxUAMSMBBasalMinutes) / 60.0,
            maxIOB = profile.max_iob,
            maxBasal = profile.max_basal,
            reasonTags = request.reason.split("; ").map { it.trim() }.filter { it.isNotEmpty() },
            modeType = null,
            modeRuntimeMin = null,
            autodriveState = "OFF",
            wcyclePhase = null,
            wcycleFactor = null,
            tbrMaxMode = null,
            tbrMaxAutoDrive = null,
            smb30min = smb30min,
            predictionAvailable = request.hasPredictions,
            predictedBg = request.predictionsAsGv.lastOrNull()?.value,
            eventualBg = null,
            inPrebolusWindow = false,
            effectiveProfile = null,
            levels = null,
            profileFactorRequest = factorRequest,
            onProfileProposal = { proposal -> journal(proposal.toJsonLine(eventId)) },
            onSyncDisposition = { disposition ->
                journal(
                    AuditorJsonlExport.TickSnapshot(
                        disposition = disposition,
                        recordedAtMs = now,
                        loopSmbU = smbProposed,
                        loopTbrUph = tbrRate,
                        loopIntervalMin = profile.SMBInterval,
                        sentinelAgreement = orchestrator.lastSentinelAdvice?.agreement,
                        sentinelSmbFactor = orchestrator.lastSentinelAdvice?.smbFactor,
                        sentinelReason = orchestrator.lastSentinelAdvice?.reason,
                    ).toJsonObject().toString()
                )
            },
        ) { verdict, result ->
            val smbFactor = when (result) {
                is DecisionResult.Applied -> if (smbProposed > 0.0) (result.bolusU ?: smbProposed) / smbProposed else 1.0
                is DecisionResult.Rejected -> 0.0
                else -> 1.0
            }
            val tbrFactor = when (result) {
                is DecisionResult.Applied -> {
                    val wanted = result.tbrUph
                    if (tbrRate != null && tbrRate > 0.0 && wanted != null) wanted / tbrRate else 1.0
                }
                else -> 1.0
            }
            writeDoses(smbFactor, tbrFactor, dateUtil.now())
            journal(AuditorJsonlExport.followupToJsonObject(eventId, dateUtil.now(), now, verdict, result).toString())
            aapsLogger.debug(LTag.APS, "AI auditor: SMB x$smbFactor, temp basal x$tbrFactor (${result.reason})")
        }
    }

    private fun writeDoses(smbFactor: Double, tbrFactor: Double, at: Long) {
        prefs.put(DoubleNonKey.LearnerAuditorSmbFactor, smbFactor.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0)
        prefs.put(DoubleNonKey.LearnerAuditorTbrFactor, tbrFactor.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0)
        prefs.put(LongNonKey.LearnerAuditorAt, at)
    }

    private fun journal(line: String) {
        runCatching { AuditorJsonlExport.appendLine(storage, storage.file(JOURNAL_FILE), line) }
            .onFailure { aapsLogger.error(LTag.APS, "AI auditor: journal write failed", it) }
    }

    private suspend fun minBgSince(from: Long, to: Long): Double? =
        runCatching { persistenceLayer.getBgReadingsDataFromTimeToTime(from, to, false) }.getOrNull()
            ?.map { it.value }?.filter { it > 0.0 }?.minOrNull()

    private suspend fun smbSince(from: Long, to: Long): Double =
        runCatching { persistenceLayer.getBolusesFromTimeToTime(from, to, true) }.getOrNull()
            ?.filter { it.isValid && it.type == BS.Type.SMB }?.sumOf { it.amount } ?: 0.0

    companion object {

        /** How often the learner calls [tick]. */
        const val TICK_MS = 60_000L
        private const val JOURNAL_FILE = "auditor_journal.jsonl"
        private const val DEFAULT_PEAK_MIN = 75
        private const val MIN_BG_LOOKBACK_MS = 75 * 60_000L
        private const val SMB_LOOKBACK_MS = 30 * 60_000L
        private const val NORMAL_TARGET_MGDL = 100.0

        /** The oref hypo threshold: min_bg - 0.5 * (min_bg - 40), or the LGS threshold when it is set and higher. */
        internal fun hypoThresholdMgdl(minBg: Double, lgsThreshold: Int?): Double {
            val oref = minBg - 0.5 * (minBg - 40.0)
            return if (lgsThreshold != null && lgsThreshold > oref) lgsThreshold.toDouble() else oref
        }
    }
}
