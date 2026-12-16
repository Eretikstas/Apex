package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.context.ContextMode
import app.aaps.plugins.aps.openAPSAIMI.context.ContextSituationPolicy
import app.aaps.plugins.aps.openAPSAIMI.context.ContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.context.SituationLevers
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android reads and writes of the context module.
 * Each method is the call that already existed at that line.
 * `String.format` and `aapsLogger` stay Android.
 */
internal interface AimiContextModuleCalls {
    fun writeSmbCeiling(value: Double?)
    fun writeSuppressSmb(value: Boolean)
    fun snapshot(): ContextSnapshot
    fun writeSnapshot(snapshot: ContextSnapshot)
    fun writeActivityActive(value: Boolean)
    fun contextModeName(): String
    fun maxSmb(): Double
    fun writeMaxSmb(value: Double)
    fun maxSmbHb(): Double
    fun writeMaxSmbHb(value: Double)
    fun intervalSmb(): Int
    fun writeIntervalSmb(value: Int)
    /** Current target in mg/dL, used to compute a raise-only context target. */
    fun targetBgMgdl(): Double
    /** Patient weight in kg, used for the per-kg SMB ceiling. */
    fun patientWeightKg(): Double
    /** Store the ISF factor for the post-fusion ISF step. 1.0 = no change. */
    fun writeIsfFactor(value: Double)
    /** Store the basal factor (< 1.0) for the ceiling at the end of setTempBasal. 1.0 = no change. */
    fun writeBasalCutFactor(value: Double)
    /** Store the factor on the insulin for food. 1.0 = no change, below 1.0 = less insulin. */
    fun writeCrFactor(value: Double)
    fun smbScaleLine(original: Double, updated: Double, factor: Float): String
    fun intervalLine(original: Int, updated: Int, extra: Int): String
    fun exerciseHyperOverride(): Boolean
    fun sportTime(): Boolean
    fun activityActive(): Boolean
    fun writeExerciseLockout(value: Boolean)
    fun logContextFailure(error: Exception)
}

internal fun decideApplyContextModule(
    bg: Double,
    iob: Double,
    cob: Double,
    rT: RT,
    preferences: Preferences,
    engine: ContextInfluenceEngine,
    consoleLog: MutableList<String>,
    calls: AimiContextModuleCalls,
): Double? {
    var contextTargetOverride: Double? = null
    // Reset per tick; set below when a context influence is computed. Enforced at finalizeAndCapSMB.
    calls.writeSmbCeiling(null)
    calls.writeSuppressSmb(false)
    calls.writeIsfFactor(1.0)
    calls.writeBasalCutFactor(1.0)
    calls.writeCrFactor(1.0)
    val contextEnabled = preferences.get(BooleanKey.OApsAIMIContextEnabled)
    if (contextEnabled) {
        try {
            consoleLog.add("═══ CONTEXT MODULE ═══")
            val contextSnapshot = calls.snapshot()
            // Keep the fresh snapshot as the tick's source of truth so the meal-priority guards
            // (legacy prebolus / meal advisor) read the same context as the finalize gate.
            calls.writeSnapshot(contextSnapshot)
            if (contextSnapshot.intentCount > 0) {
                calls.writeActivityActive(contextSnapshot.hasActivity)
                val modeStr = calls.contextModeName()
                val contextMode = when (modeStr) {
                    "CONSERVATIVE" -> ContextMode.CONSERVATIVE
                    "AGGRESSIVE" -> ContextMode.AGGRESSIVE
                    else -> ContextMode.BALANCED
                }
                val contextInfluence = engine.computeInfluence(
                    snapshot = contextSnapshot,
                    currentBG = bg,
                    iob = iob,
                    cob = cob,
                    mode = contextMode,
                )
                // Carry protective SMB caps to the universal finalize gate (robust vs upstream maxSMB resets).
                calls.writeSmbCeiling(contextInfluence.smbCeilingU)
                calls.writeSuppressSmb(contextInfluence.suppressSmb)
                consoleLog.add("🎯 Active Contexts: ${contextSnapshot.intentCount}")
                contextSnapshot.activeIntents.take(3).forEach { intent ->
                    consoleLog.add("  • ${intent::class.simpleName ?: "Unknown"}")
                }
                // Shadow only: show what the new situation levers WOULD change (ISF, target, basal, CR).
                // Nothing here changes the dose. Applying these levers is a separate, default-off step.
                val shadowLevers = ContextSituationPolicy.leversFor(contextSnapshot, bg)
                if (shadowLevers != SituationLevers.NEUTRAL) {
                    val targetDeltaMgdl = shadowLevers.targetDeltaMgdl.roundToInt()
                    val targetDeltaMmol = shadowLevers.targetDeltaMgdl / 18.0
                    consoleLog.add(
                        "  🔎 Shadow levers (not applied): ISF×${aimiFmt2(shadowLevers.isfFactor)} " +
                            "target ${if (targetDeltaMgdl >= 0) "+" else ""}${targetDeltaMgdl}mg/dL (${aimiFmt2(targetDeltaMmol)}mmol) " +
                            "basal×${aimiFmt2(shadowLevers.basalFactor)} CR×${aimiFmt2(shadowLevers.crFactor)}"
                    )
                }
                if (abs(contextInfluence.smbFactorClamp - 1.0f) > 0.05f) {
                    val origMaxSMB = calls.maxSmb()
                    val scaled = origMaxSMB * contextInfluence.smbFactorClamp
                    calls.writeMaxSmb(scaled)
                    val origHb = calls.maxSmbHb()
                    calls.writeMaxSmbHb(origHb * contextInfluence.smbFactorClamp)
                    consoleLog.add(calls.smbScaleLine(origMaxSMB, scaled, contextInfluence.smbFactorClamp))
                }
                if (contextInfluence.extraIntervalMin > 0) {
                    val origInterval = calls.intervalSmb()
                    val updated = (origInterval + contextInfluence.extraIntervalMin).coerceIn(1, 20)
                    calls.writeIntervalSmb(updated)
                    consoleLog.add(calls.intervalLine(origInterval, updated, contextInfluence.extraIntervalMin))
                }
                if (contextInfluence.preferBasal && !calls.exerciseHyperOverride()) {
                    consoleLog.add("  ⚠️ Prefers TEMP BASAL over SMB (SMB Disabled)")
                    calls.writeMaxSmb(0.0)
                    calls.writeMaxSmbHb(0.0)
                    if (contextSnapshot.hasActivity) {
                        contextTargetOverride = 150.0
                        consoleLog.add("  🎯 Sport Target Override -> 150 mg/dL")
                    }
                } else if (contextInfluence.preferBasal && calls.exerciseHyperOverride()) {
                    consoleLog.add("  🏃 Activity preferBasal skipped (hyper+exercise basal override)")
                }
                contextInfluence.reasoningSteps.take(3).forEach { reason ->
                    consoleLog.add("  → $reason")
                }
                // Apply (optional, OFF by default). The protective direction needs one key, the
                // "more insulin" direction needs a second one on top of it.
                //
                // What can be applied and what can not, by construction:
                //  - target raise : the apply site raises min/max BG and never lowers them, so a
                //                   negative delta can not reach the dose at all.
                //  - ISF raise    : less insulin, one key.
                //  - basal cut    : a ceiling at the end of setTempBasal, lowers only, one key.
                //  - ISF lower    : more insulin, needs the resistance key as well.
                //  - basal raise  : no path, the ceiling object ignores a factor of 1.0 or more.
                if (preferences.get(BooleanKey.OApsAIMIContextApplyLevers)) {
                    if (shadowLevers.targetDeltaMgdl > 0.0) {
                        val baseTarget = calls.targetBgMgdl()
                        val raised = baseTarget + shadowLevers.targetDeltaMgdl
                        contextTargetOverride = max(contextTargetOverride ?: 0.0, raised)
                        consoleLog.add(
                            "  ✅ Apply target raise: ${baseTarget.roundToInt()}→${raised.roundToInt()} mg/dL " +
                                "(+${shadowLevers.targetDeltaMgdl.roundToInt()})"
                        )
                    }
                    if (shadowLevers.isfFactor > 1.0) {
                        calls.writeIsfFactor(shadowLevers.isfFactor)
                        consoleLog.add("  ✅ Apply ISF raise ×${aimiFmt2(shadowLevers.isfFactor)} (less insulin)")
                    }
                    if (shadowLevers.basalFactor < 1.0) {
                        calls.writeBasalCutFactor(shadowLevers.basalFactor)
                        consoleLog.add("  ✅ Apply basal cut ×${aimiFmt2(shadowLevers.basalFactor)} (ceiling, less insulin)")
                    }
                    if (shadowLevers.crFactor < 1.0) {
                        calls.writeCrFactor(shadowLevers.crFactor)
                        consoleLog.add("  ✅ Apply food insulin ×${aimiFmt2(shadowLevers.crFactor)} (less insulin for the same carbs)")
                    }
                    // The per-SMB ceiling in units, tied to the live weight setting, so it grows with
                    // the child. It only ever tightens the ceiling the engine already asked for.
                    val weightCeilingU = ContextSituationPolicy.smbCeilingU(calls.patientWeightKg())
                    val engineCeilingU = contextInfluence.smbCeilingU
                    val boundedCeilingU = if (engineCeilingU != null) min(engineCeilingU, weightCeilingU) else weightCeilingU
                    calls.writeSmbCeiling(boundedCeilingU)
                    consoleLog.add(
                        "  ✅ Apply SMB ceiling ${aimiFmt2(boundedCeilingU)}U " +
                            "(${aimiFmt2(calls.patientWeightKg())}kg × ${aimiFmt2(ContextSituationPolicy.SMB_CEIL_PER_KG)}U/kg)"
                    )
                    // "More insulin" direction: a second key. Illness and stress only ask for it, and
                    // their own tables already require a high BG before they return a factor below 1.
                    if (shadowLevers.isfFactor < 1.0) {
                        if (preferences.get(BooleanKey.OApsAIMIContextApplyResistance)) {
                            calls.writeIsfFactor(shadowLevers.isfFactor)
                            consoleLog.add("  ⚠️ Apply ISF lower ×${aimiFmt2(shadowLevers.isfFactor)} (more insulin, resistance key on)")
                        } else {
                            consoleLog.add("  ⛔ ISF lower ×${aimiFmt2(shadowLevers.isfFactor)} NOT applied (resistance key off)")
                        }
                    }
                    if (shadowLevers.crFactor > 1.0) {
                        if (preferences.get(BooleanKey.OApsAIMIContextApplyResistance)) {
                            calls.writeCrFactor(shadowLevers.crFactor)
                            consoleLog.add("  ⚠️ Apply food insulin ×${aimiFmt2(shadowLevers.crFactor)} (more insulin, resistance key on)")
                        } else {
                            consoleLog.add("  ⛔ Food insulin ×${aimiFmt2(shadowLevers.crFactor)} NOT applied (resistance key off)")
                        }
                    }
                    if (shadowLevers.basalFactor > 1.0) {
                        consoleLog.add("  ⛔ Basal raise ×${aimiFmt2(shadowLevers.basalFactor)} NOT applied (ceiling lowers only)")
                    }
                    if (shadowLevers.targetDeltaMgdl < 0.0) {
                        consoleLog.add("  ⛔ Target lower ${shadowLevers.targetDeltaMgdl.roundToInt()}mg/dL NOT applied (apply site raises only)")
                    }
                }
                rT.contextEnabled = true
                rT.contextIntentCount = contextSnapshot.intentCount
                rT.contextModulation = contextInfluence.smbFactorClamp.toDouble()
            } else {
                consoleLog.add("🎯 Context: No active intents")
                calls.writeActivityActive(false)
                rT.contextEnabled = true
                rT.contextIntentCount = 0
            }
        } catch (e: Exception) {
            consoleLog.add("⚠️ Context error: ${e.message}")
            consoleLog.add("Context module failed (${e::class.simpleName}): ${e.message} — target null")
            calls.logContextFailure(e)
            rT.contextEnabled = false
        }
    } else {
        rT.contextEnabled = false
    }
    val lockout = calls.sportTime() || calls.activityActive()
    calls.writeExerciseLockout(lockout)
    if (lockout) {
        calls.writeMaxSmb(0.0)
        calls.writeMaxSmbHb(0.0)
    }
    consoleLog.add("═══════════════════════════════════")
    return contextTargetOverride
}
