package app.aaps.plugins.aps.openAPSAIMI.replay

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.LongPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.advisor.gestation.GestationalAutopilot
import app.aaps.plugins.aps.openAPSAIMI.autodrive.AutodriveEngine
import app.aaps.plugins.aps.openAPSAIMI.basal.DynamicBasalController
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdLearnedState
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiAuditor
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiBehaviorProfileSource
import app.aaps.plugins.aps.openAPSAIMI.validation.PumpCapabilityValidator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleFacade
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleLearner
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCyclePreferences
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.io.File

/**
 * Runs the whole AIMI tick over a recorded day of glucose and insulin, and prints what it would
 * command on each one.
 *
 * It is a bench, not a check: nothing here asserts, because there is no right answer to compare to.
 * It answers "what would the loop do in these fifteen hours", and it is skipped unless the
 * environment names a file to replay, so a normal test run does not touch it.
 *
 * The glucose is what the sensor really saw and the insulin on board is what the pump really gave,
 * so a dose this bench prints did NOT change the next glucose. It shows the intent of the tick at a
 * real state, not a closed loop.
 *
 * Input CSV: `ts,mgdl,iob,activity,basal`, one line per reading, oldest first.
 */
class AimiTickReplayBench {

    @Test
    fun replayARecordedDay() {
        val path = System.getenv("AIMI_REPLAY_CSV")
        assumeTrue(path != null, "set AIMI_REPLAY_CSV to a recorded day to run this bench")
        val rows = File(path!!).readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val p = line.split(",")
            Row(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble())
        }
        val configs = listOf(
            "defaults" to emptyMap<String, Any>(),
            // A child's share of a day: a cap near one unit is a third of Eva's whole basal in one shot.
            "childCaps" to mapOf<String, Any>("OApsAIMIMaxSMB" to 0.25, "OApsAIMIHighBGMaxSMB" to 0.25),
        )
        for ((label, overrides) in configs) runConfig(label, overrides, rows, path)
    }

    private fun runConfig(label: String, overrides: Map<String, Any>, rows: List<Row>, path: String) {
        val tick = newTick(overrides)
        val out = StringBuilder("ts,mgdl,iob,rate,dur,smb,reason\n")
        var smbCount = 0
        var smbSum = 0.0
        var zeroTemp = 0
        var errors = 0
        var holds = 0
        for ((i, r) in rows.withIndex()) {
            if (i < 12) continue
            val rt = try {
                tick.determine_basal(
                    glucose_status = statusFor(rows, i),
                    currenttemp = CurrentTemp(duration = 0, rate = r.basal, minutesrunning = 0),
                    iob_data_array = iobArray(r),
                    profile = profileFor(r),
                    autosens_data = AutosensResult(ratio = 1.0),
                    mealData = MealData(),
                    microBolusAllowed = true,
                    currentTime = r.ts,
                    flatBGsDetected = false,
                    dynIsfMode = true,
                    uiInteraction = Mockito.mock(UiInteraction::class.java),
                )
            } catch (t: Throwable) {
                errors++
                if (errors <= 3) println("TICK ERROR at $i: ${t::class.simpleName}: ${t.message}")
                null
            }
            if (rt != null && holds < 3 && rt.reason.toString().contains("safe hold")) {
                holds++
                println("HOLD at $i bg=${r.mgdl}: " + (rt.consoleError?.joinToString(" / ") ?: "no console"))
            }
            if (rt != null) {
                val smb = rt.units ?: 0.0
                if (smb > 0.0) { smbCount++; smbSum += smb }
                if (rt.rate == 0.0 && (rt.duration ?: 0) > 0) zeroTemp++
                out.append(r.ts).append(',').append(r.mgdl).append(',').append(r.iob).append(',')
                    .append(rt.rate ?: -1.0).append(',').append(rt.duration ?: -1).append(',')
                    .append(smb).append(',').append('"')
                    .append((rt.reason.toString()).replace("\"", "'").replace("\n", " | ").take(4000))
                    .append('"').append('\n')
            }
        }
        val report = File("$path.$label.csv")
        report.writeText(out.toString())
        println("REPLAY[$label] ticks=${rows.size - 12} errors=$errors smb=$smbCount sum=${"%.2f".format(smbSum)} zeroTemp=$zeroTemp -> ${report.absolutePath}")
    }

    private class Row(val ts: Long, val mgdl: Double, val iob: Double, val activity: Double, val basal: Double)

    private fun statusFor(rows: List<Row>, i: Int): GlucoseStatusAIMI {
        val now = rows[i]
        fun at(back: Int) = rows[(i - back).coerceAtLeast(0)].mgdl
        val delta = now.mgdl - at(1)
        val shortAvg = (now.mgdl - at(3)) / 3.0
        val longAvg = (now.mgdl - at(9)) / 9.0
        return GlucoseStatusAIMI(
            glucose = now.mgdl, noise = 0.0, delta = delta, shortAvgDelta = shortAvg, longAvgDelta = longAvg, date = now.ts
        )
    }

    private fun iobArray(r: Row) = Array(48) { i ->
        val time = r.ts + i * 5 * 60_000L
        IobTotal(
            time = time, iob = r.iob, activity = r.activity, lastBolusTime = r.ts - 3_600_000L,
            iobWithZeroTemp = IobTotal(time = time, iob = r.iob, activity = r.activity)
        )
    }

    // Eva's own profile: basal 0.2-0.35 U/h, ISF 7.5-8.5 mmol/L per U, CR 15-17 g/U, target 6.0 mmol/L.
    private fun profileFor(r: Row) = OapsProfileAimi(
        dia = 6.0, min_5m_carbimpact = 8.0, max_iob = 5.0, max_daily_basal = 0.35, max_basal = 1.4,
        min_bg = 108.0, max_bg = 108.0, target_bg = 108.0, carb_ratio = 16.0, sens = 140.0,
        autosens_adjust_targets = false, max_daily_safety_multiplier = 3.0, current_basal_safety_multiplier = 4.0,
        high_temptarget_raises_sensitivity = false, low_temptarget_lowers_sensitivity = false,
        sensitivity_raises_target = false, resistance_lowers_target = false, adv_target_adjustments = false,
        exercise_mode = false, half_basal_exercise_target = 160, maxCOB = 120, skip_neutral_temps = false,
        remainingCarbsCap = 90, enableUAM = true, A52_risk_enable = false, SMBInterval = 3,
        enableSMB_with_COB = true, enableSMB_with_temptarget = true, allowSMB_with_high_temptarget = false,
        enableSMB_always = true, enableSMB_after_carbs = true, maxSMBBasalMinutes = 30, maxUAMSMBBasalMinutes = 30,
        bolus_increment = 0.05, carbsReqThreshold = 8, current_basal = r.basal, temptargetSet = false,
        autosens_max = 1.4, out_units = "mmol/L", lgsThreshold = 72, variable_sens = 140.0, insulinDivisor = 75,
        TDD = 12.0, peakTime = 55.0, futureActivity = 0.0, sensorLagActivity = r.activity,
        historicActivity = 0.0, currentActivity = r.activity,
    )

    private fun newTick(overrides: Map<String, Any> = emptyMap()): DetermineBasalaimiSMB2 {
        val rh = Mockito.mock(TextResolver::class.java, Answer { inv: InvocationOnMock ->
            if (inv.method.name == "gs") "phrase" else null
        })
        val tick = DetermineBasalaimiSMB2(
            profileUtil = Mockito.mock(ProfileUtil::class.java, Chain),
            fabricPrivacy = Mockito.mock(FabricPrivacy::class.java, Chain),
            preferences = defaultPreferences(overrides),
            pkPdLearnedState = Mockito.mock(PkPdLearnedState::class.java, Chain),
            gestationalAutopilot = Mockito.mock(GestationalAutopilot::class.java, Chain),
            auditorOrchestrator = Mockito.mock(AimiAuditor::class.java, Chain),
            behaviorProfileSource = Mockito.mock(AimiBehaviorProfileSource::class.java, Chain),
            uiInteraction = Mockito.mock(UiInteraction::class.java),
            notificationManager = Mockito.mock(NotificationManager::class.java),
            wCycleFacade = Mockito.mock(WCycleFacade::class.java, Chain),
            wCyclePreferences = Mockito.mock(WCyclePreferences::class.java, Chain),
            wCycleLearner = Mockito.mock(WCycleLearner::class.java, Chain),
            pumpCapabilityValidator = Mockito.mock(PumpCapabilityValidator::class.java, Chain),
            dynamicBasalController = Mockito.mock(DynamicBasalController::class.java, Chain),
            autodriveEngine = Mockito.mock(AutodriveEngine::class.java, Chain),
            rh = rh,
        )
        // Every injected field the graph would fill. A deep stub answers whatever the tick asks of it.
        var type: Class<*>? = tick.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                if (field.type.isPrimitive || field.type.isArray) continue
                field.isAccessible = true
                if (field.get(tick) != null) continue
                val mock = runCatching { Mockito.mock(field.type, Chain) }.getOrNull() ?: continue
                runCatching { field.set(tick, mock) }
            }
            type = type.superclass
        }
        return tick
    }

    /**
     * Every preference at the value a fresh install has, which is what a first v14 day would run on.
     *
     * [overrides] names the few keys this bench changes, by key name, so a run can ask "and what if
     * this one were on".
     */
    private fun defaultPreferences(overrides: Map<String, Any> = emptyMap()): Preferences =
        Mockito.mock(Preferences::class.java, Answer { inv ->
            val key = inv.arguments.firstOrNull()
            val name = (key as? Enum<*>)?.name
            when (inv.method.name) {
                "get" -> overrides[name] ?: when (key) {
                    is DoublePreferenceKey -> key.defaultValue
                    is BooleanPreferenceKey -> key.defaultValue
                    is IntPreferenceKey -> key.defaultValue
                    is LongPreferenceKey -> key.defaultValue
                    is StringPreferenceKey -> key.defaultValue
                    is DoubleNonPreferenceKey -> key.defaultValue
                    is BooleanNonPreferenceKey -> key.defaultValue
                    is IntNonPreferenceKey -> key.defaultValue
                    is LongNonPreferenceKey -> key.defaultValue
                    is StringNonPreferenceKey -> key.defaultValue
                    else -> zeroFor(inv)
                }
                "getIfExists" -> overrides[name]
                else -> zeroFor(inv)
            }
        })

    /**
     * What a stand-in dependency answers: nothing, in the shape the caller expects.
     *
     * A plain mock answers null to everything, and the tick reads an enum or a status object from
     * several of them without checking - one null and the whole tick lands in its safe hold. A deep
     * stub is the usual cure but it answers null for an enum, which is the same wall. So: zero for
     * numbers, false for flags, an empty text or list, the FIRST constant of an enum (the engines
     * here order theirs with "off" or "unknown" first), and another such stand-in for anything else.
     */
    private object Chain : Answer<Any?> {

        /**
         * What a suspending read answers. The words in its name say whether it asks a store for many
         * records - then an empty list - or for one thing, a profile, a sum or a report, which answers
         * nothing. A wrong guess here is not silent: the tick lands in its safe hold and says so.
         */
        private fun suspendAnswer(inv: InvocationOnMock): Any? {
            val name = inv.method.name
            val many = listOf(
                "Boluses", "Basals", "Carbs", "Readings", "Events", "Rates", "Records", "Entries",
                "Values", "Steps", "Changes", "Targets", "Offsets", "Notes", "Datas",
            ).any { name.contains(it) }
            return if (many) emptyList<Any>() else null
        }

        /**
         * Zero, except where the tick multiplies by the answer: there zero would wipe out the dose it
         * is sizing, and "no opinion" is one. The names are those the engines use for a factor.
         */
        private fun neutralNumber(inv: InvocationOnMock): Double {
            val name = inv.method.name.lowercase()
            val multiplier = listOf("mult", "factor", "ratio", "scale", "gain", "weight").any { name.contains(it) }
            return if (multiplier) 1.0 else 0.0
        }

        private fun isSuspend(inv: InvocationOnMock): Boolean =
            inv.method.parameterTypes.lastOrNull()?.name == "kotlin.coroutines.Continuation"

        override fun answer(inv: InvocationOnMock): Any? {
            val t = inv.method.returnType
            return when {
                t == Void.TYPE                       -> null
                t == java.lang.Boolean.TYPE || t == java.lang.Boolean::class.java -> false
                t == Integer.TYPE || t == Integer::class.java -> 0
                t == java.lang.Long.TYPE || t == java.lang.Long::class.java -> 0L
                t == java.lang.Double.TYPE || t == java.lang.Double::class.java -> neutralNumber(inv)
                t == java.lang.Float.TYPE || t == java.lang.Float::class.java -> 0f
                t == String::class.java              -> ""
                // A suspending read erases its answer to Object. Almost every one the tick makes asks a
                // store for a list of records, so an empty list is the answer that keeps the tick going;
                // the few that answer one record are stubbed by name below.
                t == Any::class.java                 -> if (isSuspend(inv)) suspendAnswer(inv) else null
                t.isEnum                             -> t.enumConstants.firstOrNull()
                t.isArray                            -> java.lang.reflect.Array.newInstance(t.componentType, 0)
                List::class.java.isAssignableFrom(t) -> emptyList<Any>()
                Set::class.java.isAssignableFrom(t)  -> emptySet<Any>()
                Map::class.java.isAssignableFrom(t)  -> emptyMap<Any, Any>()
                else                                 -> runCatching { Mockito.mock(t, this) }.getOrNull()
            }
        }
    }

    private fun zeroFor(inv: InvocationOnMock): Any? = when (inv.method.returnType) {
        java.lang.Boolean.TYPE -> false
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Double.TYPE -> 0.0
        java.lang.Float.TYPE -> 0f
        String::class.java -> ""
        else -> null
    }
}
