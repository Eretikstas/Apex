package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt3

/** Hour, pregnancy flag and the basal/ISF fields this stage writes. */
internal data class AimiBasalPaiStage(
    val timenowHour: Int,
    val sixAMHour: Int,
    val pregnancyEnable: Boolean,
    /** What PAI decided this tick. See [PaiState]. */
    val paiState: String = PaiState.NONE,
    /** The factor PAI applied to ISF. 1.0 means PAI looked but changed nothing. */
    val paiFactor: Double = 1.0,
    /** ISF in mg/dL/U before PAI. */
    val paiIsfBefore: Double = 0.0,
    /** ISF in mg/dL/U after PAI. */
    val paiIsfAfter: Double = 0.0,
    /** Minutes to the insulin activity peak PAI judged on. Negative means the peak is past. */
    val paiIobPeakMinutes: Double = 0.0,
)

/**
 * The names PAI reports in `RT.paiState`. They are written to the Nightscout device status, so
 * they are stable: rename one and every past record stops matching.
 */
internal object PaiState {

    /** PAI did not look at all, or looked and left ISF alone. */
    const val NONE = "NONE"
    /** BG rising and the insulin peak is badly timed, so ISF is cut a little (more insulin). */
    const val SOFT = "SOFT"
    /** BG rising and the insulin activity is about to drop, so ISF is cut (more insulin). */
    const val PROACTIVE = "PROACTIVE"
    /** BG rising but the insulin peak is still coming, so PAI waits. */
    const val PATIENT = "PATIENT"
    /** BG high and flat while the insulin fades, so ISF is cut a little against the rebound. */
    const val ANTI_REBOUND = "ANTI_REBOUND"
}

/** Field reads and writes of `runBasalAimiTddCarbLimitsTirEarlyBasalAndPaiIsf`, each at its line. */
internal interface AimiBasalPaiState {
    fun basalAimi(): Float
    fun setBasalAimi(value: Float)
    fun ci(): Float
    fun setCi(value: Float)
    fun aimiLimit(): Float
    fun setAimiLimit(value: Float)
    fun adaptiveMult(): Double
    fun setVariableSensitivity(value: Float)
}

/** `basalDecisionEngine.smoothBasalRate`. */
internal fun interface AimiSmoothBasalRate {
    fun smooth(tddRecent: Float, tddPrevious: Float, currentBasalRate: Float): Float
}

/** `unifiedReactivityLearner.globalFactor`, read only on the hour branches. */
internal fun interface AimiUnifiedReactivityFactor {
    fun globalFactor(): Double
}

/**
 * `runBasalAimiTddCarbLimitsTirEarlyBasalAndPaiIsf`.
 *
 * TDD basal, carb limit, pregnancy TIR scale, acceleration boost, early basal and PAI ISF decide
 * here. Smoothing, the local hour and the unified reactivity factor stay ports, called at the same
 * lines. This function has no swallowed [Exception].
 */
internal fun decideBasalAimiTddCarbLimitsTirEarlyBasalAndPaiIsf(
    glucoseStatus: GlucoseStatusAIMI,
    profile: OapsProfileAimi,
    profileCurrentBasal: Double,
    bg: Double,
    delta: Float,
    tdd7Days: Double,
    tdd7P: Double,
    paiBaseSensitivity: Double,
    honeymoon: Boolean,
    tirbasal3B: Double?,
    tirbasalhAP: Double?,
    lastHourTIRAbove: Double?,
    iobPeakMinutes: Double,
    iobActivityIn30Min: Double,
    iobActivityNow: Double,
    preferences: Preferences,
    consoleLog: MutableList<String>,
    state: AimiBasalPaiState,
    smooth: AimiSmoothBasalRate,
    hour: AimiDecisionLocalHour,
    reactivity: AimiUnifiedReactivityFactor,
    gestationApplied: Boolean = false,
): AimiBasalPaiStage {
    if (tdd7Days.toFloat() != 0.0f) {
        state.setBasalAimi((tdd7Days / preferences.get(DoubleKey.OApsAIMIweight)).toFloat())
    } else {
        state.setBasalAimi(profileCurrentBasal.toFloat())
        consoleLog.add("TDDis 0 -> Baseline Basal: ${state.basalAimi()}U/h")
    }
    state.setBasalAimi(smooth.smooth(tdd7P.toFloat(), tdd7Days.toFloat(), state.basalAimi()))
    if (tdd7Days.toFloat() != 0.0f) {
        state.setCi((450 / tdd7Days).toFloat())
        @Suppress("UNUSED_VARIABLE")
        val learnedBasalForLimit = state.basalAimi() * state.adaptiveMult()
        state.setAimiLimit(
            (preferences.get(DoubleKey.OApsAIMICHO) / (450 / tdd7Days)).toFloat() * state.adaptiveMult().toFloat(),
        )
    }

    val choKey = preferences.get(DoubleKey.OApsAIMICHO)
    state.setAimiLimit(
        when {
            state.ci() != 0.0f && state.ci().isFinite() -> (choKey / state.ci()).toFloat()
            else -> (choKey / profile.carb_ratio).toFloat()
        },
    )

    if (state.adaptiveMult() != 1.0) {
        state.setAimiLimit(state.aimiLimit() * state.adaptiveMult().toFloat())
    }
    val timenowCaptured = hour.hour()
    val sixAMHourCaptured = 6

    val pregnancyEnableCaptured = preferences.get(BooleanKey.OApsAIMIpregnancy)

    // Pregnancy scale of the TDD basal. Only while the gestational autopilot is really applied (switch
    // on AND a valid due date that is not past term), so a wrong date or a forgotten switch after birth
    // never doubles the basal. Lows come first: with more than PREGNANCY_LOW_PCT % under 65 mg/dL over
    // the 3-day window the basal is cut, whatever the highs.
    if (tirbasal3B != null && pregnancyEnableCaptured && gestationApplied) {
        val useUnified = preferences.get(BooleanKey.OApsAIMIUnifiedReactivityEnabled)
        val before = state.basalAimi()
        val (mult, why) = when {
            tirbasal3B > PREGNANCY_LOW_PCT -> 0.85 to "lows ${aimiFmt1(tirbasal3B)}% < 65 (3d)"
            tirbasalhAP != null && tirbasalhAP >= 5 -> 2.0 to "last hour > 100 ${aimiFmt1(tirbasalhAP)}%"
            lastHourTIRAbove != null && lastHourTIRAbove >= 2 -> 1.8 to "last hour > 140 ${aimiFmt1(lastHourTIRAbove)}%"
            else -> {
                val nightBeforeSix = timenowCaptured < sixAMHourCaptured
                val base = when {
                    nightBeforeSix && honeymoon -> 1.2
                    nightBeforeSix -> 1.4
                    honeymoon -> 1.4
                    else -> 1.6
                }
                val factor = if (useUnified) reactivity.globalFactor() else 1.0
                consoleLog.add("Reactivity (${if (nightBeforeSix) "< 6AM" else ">= 6AM"}): enabled=$useUnified, factor=${aimiFmt3(factor)}")
                base * factor to "hour ${timenowCaptured}h"
            }
        }
        state.setBasalAimi((state.basalAimi() * mult).toFloat())
        consoleLog.add("🤰 GESTATION basalAimi x${aimiFmt2(mult)} ($why): ${aimiFmt2(before.toDouble())}->${aimiFmt2(state.basalAimi().toDouble())}U/h")
    }

    state.setBasalAimi(
        if (honeymoon && state.basalAimi() > profileCurrentBasal * 2) {
            (profileCurrentBasal.toFloat() * 2)
        } else {
            state.basalAimi()
        },
    )

    state.setBasalAimi(if (state.basalAimi() < 0.0f) 0.0f else state.basalAimi())
    val deltaAcceleration = glucoseStatus.delta - glucoseStatus.shortAvgDelta
    if (deltaAcceleration > 1.5 && bg > 130) {
        val boostFactor = 1.2f
        state.setBasalAimi((state.basalAimi() * boostFactor).coerceAtMost(profile.max_basal.toFloat()))
        consoleLog.add("Basal boosté (+20%) pour accélération BG.")
    } else if (bg in 80.0..115.0 && glucoseStatus.delta > 1.0) {
        var earlyFactor = 1.0f
        if (deltaAcceleration > 0.5) {
            earlyFactor = 1.25f
            consoleLog.add("Early Basal: Accélération détectée en zone basse (+25%)")
        } else {
            earlyFactor = 1.15f
            consoleLog.add("Early Basal: Montée progressive (+15%)")
        }

        val safeCap = (profileCurrentBasal * 1.5).toFloat()
        state.setBasalAimi((state.basalAimi() * earlyFactor).coerceAtMost(safeCap))
    }
    var newVariableSensitivity = paiBaseSensitivity
    // Kept for the Nightscout export, so PAI can be measured after the fact and not only read in
    // the console log, which never reaches the device status document.
    var paiState = PaiState.NONE
    var paiFactor = 1.0

    consoleLog.add("PAI Logic: Base ISF=${aimiFmt1(paiBaseSensitivity)}")

    if (delta > 1.5 && bg > 120) {
        val urgencyFactor = when {
            iobPeakMinutes > 45 || iobPeakMinutes < -30 -> {
                // Was 0.60 upstream. For a child after a hypo that cut was too deep, so ISF is cut to 0.85 only.
                consoleLog.add("PAI: BG rising & IOB badly timed. SOFT (0.85).")
                paiState = PaiState.SOFT
                0.85
            }
            iobActivityIn30Min < iobActivityNow * 0.9 -> {
                consoleLog.add("PAI: BG rising & IOB activity will drop. PROACTIVE.")
                paiState = PaiState.PROACTIVE
                0.90
            }
            iobPeakMinutes in 0.0..45.0 -> {
                consoleLog.add("PAI: BG rising but IOB peak is coming. PATIENT.")
                paiState = PaiState.PATIENT
                1.0
            }
            else -> 1.0
        }
        newVariableSensitivity *= urgencyFactor
        paiFactor *= urgencyFactor
        if (urgencyFactor != 1.0) {
            consoleLog.add(
                "PAI: Urgency factor ${aimiFmt2(urgencyFactor)} applied. New ISF=${aimiFmt1(newVariableSensitivity)}",
            )
        }
    }

    if (delta in -1.0..1.5 && bg > 140) {
        if (iobActivityIn30Min < iobActivityNow * 0.8) {
            consoleLog.add("PAI: BG high/stable but IOB will fade. Anti-rebound.")
            newVariableSensitivity *= 0.95
            paiFactor *= 0.95
            paiState = PaiState.ANTI_REBOUND
        }
    }

    state.setVariableSensitivity(newVariableSensitivity.toFloat())

    return AimiBasalPaiStage(
        timenowHour = timenowCaptured,
        sixAMHour = sixAMHourCaptured,
        pregnancyEnable = pregnancyEnableCaptured,
        paiState = paiState,
        paiFactor = paiFactor,
        paiIsfBefore = paiBaseSensitivity,
        paiIsfAfter = newVariableSensitivity,
        paiIobPeakMinutes = iobPeakMinutes,
    )
}

/** Share of the 3-day window under 65 mg/dL (%) above which the pregnancy basal scale cuts instead of adding. */
internal const val PREGNANCY_LOW_PCT = 5.0
