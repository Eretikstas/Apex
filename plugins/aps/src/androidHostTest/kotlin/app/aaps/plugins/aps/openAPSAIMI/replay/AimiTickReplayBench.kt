package app.aaps.plugins.aps.openAPSAIMI.replay

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.utils.DateUtil
import androidx.collection.LongSparseArray
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.data.format.NumberFormat
import app.aaps.shared.tests.AAPSLoggerTest
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAIMI.AIMIAdaptiveBasal
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.autodrive.estimator.ContinuousStateEstimator
import app.aaps.plugins.aps.openAPSAIMI.autodrive.controller.MpcController
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveAuditor
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveDataBackfiller
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveDataLake
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.MechanismAttentionGate
import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.ControlBarrierShield
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStudyLocations
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.OnlineLearner
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalDecisionEngine
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalPlanner
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.context.ContextManager
import app.aaps.plugins.aps.openAPSAIMI.context.ContextParser
import app.aaps.plugins.aps.openAPSAIMI.control.StraightLineTubeAdvisor
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalNeuralLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIInsulinDecisionAdapterMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIPhysioContextStoreMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiContextLlm
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiHealthContext
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPhysioSource
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryGuard
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiLogger
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorageHelper
import app.aaps.plugins.aps.openAPSAIMI.utils.AndroidAimiStorage
import kotlin.io.path.createTempDirectory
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
        val childCaps = mapOf<String, Any>("OApsAIMIMaxSMB" to 0.25, "OApsAIMIHighBGMaxSMB" to 0.25)
        val configs = listOf(
            Config("defaults", emptyMap(), allAimiOn = false),
            // A child's share of a day: a cap near one unit is a third of Eva's whole basal in one shot.
            Config("childCaps", childCaps, allAimiOn = false),
            // Every AIMI mechanism switched on, which no fresh install has: the PKPD module, the
            // governors, the prediction authority, the anticipation floors, the hyper release.
            Config("allMechanisms", childCaps, allAimiOn = true),
        )
        for (c in configs) runConfig(c, rows, path)
    }

    private class Config(val label: String, val overrides: Map<String, Any>, val allAimiOn: Boolean)

    private fun runConfig(config: Config, rows: List<Row>, path: String) {
        val label = config.label
        val history = History(File(path))
        val tick = newTick(config, history)
        val out = StringBuilder("ts,mgdl,iob,rate,dur,smb,reason\n")
        var smbCount = 0
        var smbSum = 0.0
        var zeroTemp = 0
        var errors = 0
        var holds = 0
        for ((i, r) in rows.withIndex()) {
            if (i < 12) continue
            history.now = r.ts
            history.iob = r.iob
            history.activity = r.activity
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
                    // What the plugin passes on a phone: the insulin really in the pump.
                    effective_dia_hours = 6.0,
                    effective_peak_minutes = 55.0,
                )
            } catch (t: Throwable) {
                errors++
                if (errors <= 3) println("TICK ERROR at $i: ${t::class.simpleName}: ${t.message}")
                null
            }
            // A tick that lands in the safe hold decided nothing: it is counted and the first one is
            // printed with its console, because that is where the cause is written.
            if (rt != null && rt.reason.toString().contains("safe hold")) {
                holds++
                if (holds == 1) println("HOLD[$label] at $i bg=${r.mgdl}: " + (rt.consoleError?.joinToString(" / ")?.take(600) ?: "no console"))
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
        println("REPLAY[$label] ticks=${rows.size - 12} errors=$errors holds=$holds smb=$smbCount sum=${"%.2f".format(smbSum)} zeroTemp=$zeroTemp -> ${report.absolutePath}")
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

    /**
     * The day itself: the readings the sensor made, the insulin the pump gave and the carbs that
     * were entered, answered to the tick through the two stores it reads.
     *
     * [now] is moved to each reading before the tick runs, so every "how long ago" the engines ask
     * is the real one of that moment, not the wall clock of the test machine.
     */
    private class History(csv: File) {

        var now: Long = 0L
        var iob: Double = 0.0
        var activity: Double = 0.0

        /** The insulin in the pump: six hours of action with its peak at 55 minutes. */
        private val insulin = ICfg("Replay", peak = 55, dia = 6.0, concentration = 1.0)

        /** Her own numbers: about seven units of basal and five of bolus in a day. */
        private val basalPerDay = 6.9
        private val bolusPerDay = 5.1

        private val boluses = mutableListOf<BS>()
        private val carbs = mutableListOf<CA>()
        private val tempBasals = mutableListOf<TB>()
        val readings = mutableListOf<GV>()

        init {
            val events = File(csv.path + ".events")
            if (events.exists()) for (line in events.readLines().drop(1).filter { it.isNotBlank() }) {
                val p = line.split(",")
                val ts = p[1].toLong()
                when (p[0]) {
                    "bolus", "smb" -> boluses += BS(
                        timestamp = ts, amount = p[2].toDouble(),
                        type = if (p[0] == "smb") BS.Type.SMB else BS.Type.NORMAL, iCfg = insulin,
                    )
                    "carb"         -> carbs += CA(timestamp = ts, amount = p[2].toDouble(), duration = 0L)
                    "tbr"          -> {
                        val minutes = p[3].toLong()
                        if (minutes > 0) tempBasals += TB(
                            timestamp = ts, type = TB.Type.NORMAL, isAbsolute = true,
                            rate = p[4].toDouble(), duration = minutes * 60_000L,
                        )
                    }
                }
            }
            for (line in csv.readLines().drop(1).filter { it.isNotBlank() }) {
                val p = line.split(",")
                readings += GV(
                    timestamp = p[0].toLong(), raw = null, value = p[1].toDouble(),
                    trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN,
                )
            }
        }

        val dateUtil: DateUtil = Mockito.mock(DateUtil::class.java, Answer { inv ->
            if (inv.method.name == "now") now else Chain.answer(inv)
        })

        /** The two stores answer from the day, cut at [now]: nothing from the future reaches the tick. */
        val persistenceLayer: PersistenceLayer = Mockito.mock(PersistenceLayer::class.java, Answer { inv ->
            val name = inv.method.name
            val args = inv.arguments.filterIsInstance<Long>()
            val from = args.getOrNull(0) ?: 0L
            val to = args.getOrNull(1)?.takeIf { it > from } ?: now
            when {
                name.startsWith("getBoluses")          -> boluses.filter { it.timestamp in from..to }
                name == "getNewestBolus"               -> boluses.lastOrNull { it.timestamp <= now }
                name == "getNewestBolusOfType"         -> boluses.lastOrNull { it.timestamp <= now && it.type == inv.arguments[0] }
                name.startsWith("getCarbs")            -> carbs.filter { it.timestamp in from..to }
                name.startsWith("getTemporaryBasals")  -> tempBasals.filter { it.timestamp in from..to }
                name.startsWith("getBgReadings")       -> readings.filter { it.timestamp in from..to }
                else                                   -> Chain.answer(inv)
            }
        })

        /** The day's insulin as the pump gave it: what every "how much does she use" asks for. */
        val tddCalculator: TddCalculator = Mockito.mock(TddCalculator::class.java, Answer { inv ->
            val day = TDD(timestamp = now, basalAmount = basalPerDay, bolusAmount = bolusPerDay, totalAmount = basalPerDay + bolusPerDay)
            when (inv.method.name) {
                "calculateToday", "calculateDaily", "calculateInterval" -> day
                "calculate"                                            -> LongSparseArray<TDD>().apply {
                    for (d in 0 until 7) put(now - d * 86_400_000L, day)
                }
                else                                                   -> Chain.answer(inv)
            }
        })

        /** The profile in force: the tick reads the insulin of the pump from it, and the PKPD needs it. */
        val profileFunction: ProfileFunction = Mockito.mock(ProfileFunction::class.java, Answer { inv ->
            when (inv.method.name) {
                "getProfile", "getEffectiveProfile" -> effectiveProfile
                "getRunningOrRequestedICfg"         -> insulin
                "getUnits"                          -> GlucoseUnit.MMOL
                else                                -> Chain.answer(inv)
            }
        })

        private val effectiveProfile: EffectiveProfile = Mockito.mock(EffectiveProfile::class.java, Answer { inv ->
            when (inv.method.name) {
                "getICfg", "getIcfg" -> insulin
                "getDia"             -> 6.0
                else                 -> Chain.answer(inv)
            }
        })

        val iobCobCalculator: IobCobCalculator = Mockito.mock(IobCobCalculator::class.java, Answer { inv ->
            when (inv.method.name) {
                "getAds"                        -> autosensDataStore
                "calculateFromTreatmentsAndTemps",
                "calculateIobFromBolus"         -> IobTotal(time = now, iob = iob, activity = activity)
                "calculateIobArrayForSMB",
                "calculateIobArrayInDia"        -> Array(48) { i ->
                    val t = now + i * 5 * 60_000L
                    IobTotal(time = t, iob = iob, activity = activity, iobWithZeroTemp = IobTotal(time = t, iob = iob, activity = activity))
                }
                "getMealDataWithWaitingForCalculationFinish" -> MealData()
                else                            -> Chain.answer(inv)
            }
        })

        private val autosensDataStore: AutosensDataStore = Mockito.mock(AutosensDataStore::class.java, Answer { inv ->
            when (inv.method.name) {
                // Newest first, as the calculators read it, and never a reading from after this tick.
                "getBucketedDataTableCopy" -> readings.filter { it.timestamp <= now }
                    .sortedByDescending { it.timestamp }
                    .map { InMemoryGlucoseValue(timestamp = it.timestamp, value = it.value, trendArrow = it.trendArrow) }
                    .toMutableList()

                "getBgReadings", "getBucketedData" -> readings.filter { it.timestamp <= now }.sortedByDescending { it.timestamp }
                else                               -> Chain.answer(inv)
            }
        })
    }

    /**
     * The tick with its own engines, not stand-ins.
     *
     * Everything that shapes a dose is built for real: the learners, the autodrive stack, the
     * physiological adapter, the context engine, the basal planner, the trajectory guard. They need
     * only a logger, the preferences, a folder and the two stores, so there is no reason to mock
     * them, and a mocked learner answers a multiplier of zero that wipes out the dose it was meant
     * to shape. What stays a stand-in: the pump, the user interface, the auditor's notifier, the
     * language model of the context engine and the cycle module - none of them size insulin here.
     */
    private fun newTick(config: Config, history: History): DetermineBasalaimiSMB2 {
        val log = AAPSLoggerTest()
        val prefs = defaultPreferences(config)
        val fmt = PlainFormatter()
        val dir = createTempDirectory("aimi-replay").toFile().also { it.deleteOnExit() }
        val helper = Mockito.mock(AimiStorageHelper::class.java, Answer { inv: InvocationOnMock ->
            when (inv.method.name) {
                "getAimiFile"            -> File(dir, inv.arguments[0] as String)
                "getAimiDirectory"       -> dir
                "appScopedExternalDir"   -> dir
                "getHealthReport"        -> "replay folder ${dir.absolutePath}"
                else                     -> Chain.answer(inv)
            }
        })
        val storage = AndroidAimiStorage(helper)
        val rh = Mockito.mock(TextResolver::class.java, Answer { inv: InvocationOnMock ->
            if (inv.method.name == "gs") "phrase" else null
        })
        val dateUtil = history.dateUtil
        val persistence = history.persistenceLayer
        val iobCob = history.iobCobCalculator

        val estimator = ContinuousStateEstimator(log)
        val adaptiveBasal = AIMIAdaptiveBasal(log, fmt)
        val tick = DetermineBasalaimiSMB2(
            profileUtil = Mockito.mock(ProfileUtil::class.java, Chain),
            fabricPrivacy = Mockito.mock(FabricPrivacy::class.java, Chain),
            preferences = prefs,
            pkPdLearnedState = PkPdLearnedState(),
            gestationalAutopilot = Mockito.mock(GestationalAutopilot::class.java, Chain),
            auditorOrchestrator = Mockito.mock(AimiAuditor::class.java, Chain),
            behaviorProfileSource = Mockito.mock(AimiBehaviorProfileSource::class.java, Chain),
            uiInteraction = Mockito.mock(UiInteraction::class.java),
            notificationManager = Mockito.mock(NotificationManager::class.java),
            wCycleFacade = Mockito.mock(WCycleFacade::class.java, Chain),
            wCyclePreferences = Mockito.mock(WCyclePreferences::class.java, Chain),
            wCycleLearner = Mockito.mock(WCycleLearner::class.java, Chain),
            pumpCapabilityValidator = Mockito.mock(PumpCapabilityValidator::class.java, Chain),
            dynamicBasalController = DynamicBasalController(log),
            autodriveEngine = AutodriveEngine(
                log, estimator, MpcController(log, prefs), ControlBarrierShield(log), OnlineLearner(log),
                AutodriveAuditor(), AutodriveDataLake(log, storage), AutodriveDataBackfiller(log, storage, persistence),
                MechanismAttentionGate(log, storage),
            ),
            rh = rh,
        )
        val real = mapOf<String, Any>(
            "aapsLogger" to log,
            "aimiLogger" to AimiLogger(log),
            "storage" to storage,
            "dateUtil" to dateUtil,
            "persistenceLayer" to persistence,
            "iobCobCalculator" to iobCob,
            "tddCalculator" to history.tddCalculator,
            "profileFunction" to history.profileFunction,
            "continuousStateEstimator" to estimator,
            "trajectoryGuard" to TrajectoryGuard(log),
            "contextInfluenceEngine" to ContextInfluenceEngine(log),
            "straightLineTubeAdvisor" to StraightLineTubeAdvisor(prefs, log),
            "basalLearner" to BasalLearner(log, storage),
            "basalNeuralLearner" to BasalNeuralLearner(prefs, storage, log),
            "unifiedReactivityLearner" to UnifiedReactivityLearner(persistence, dateUtil, prefs, log, storage),
            "basalDecisionEngine" to BasalDecisionEngine(rh, adaptiveBasal, BasalPlanner(adaptiveBasal, log)),
            "glucoseStatusCalculatorAimi" to GlucoseStatusCalculatorAimi(log, iobCob, dateUtil, fmt, DeltaCalculator(log), prefs),
            "contextManager" to ContextManager(
                Mockito.mock(AimiContextLlm::class.java, Chain), ContextParser(log), prefs, log, persistence, dateUtil
            ),
            "physioAdapter" to AIMIInsulinDecisionAdapterMTR(
                Mockito.mock(AimiHealthContext::class.java, Chain), persistence,
                Mockito.mock(AimiPhysioSource::class.java, Chain),
                AIMIPhysioContextStoreMTR(log, storage, Mockito.mock(AimiStudyLocations::class.java, Chain)),
                CosineTrajectoryGate(prefs, log), prefs, log,
            ),
        )
        for ((name, value) in real) setField(tick, name, value)
        // Whatever the graph would still fill: a stand-in that answers in the shape of the question.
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

    private fun setField(target: Any, name: String, value: Any) {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            runCatching {
                type!!.getDeclaredField(name).also { it.isAccessible = true }.set(target, value)
                return
            }
            type = type.superclass
        }
        error("no field $name on the tick")
    }

    private class PlainFormatter : DecimalFormatter {
        override fun to0Decimal(value: Double): String = String.format("%.0f", value)
        override fun to0Decimal(value: Double, unit: String): String = "${to0Decimal(value)} $unit"
        override fun to1Decimal(value: Double): String = String.format("%.1f", value)
        override fun to1Decimal(value: Double, unit: String): String = "${to1Decimal(value)} $unit"
        override fun to2Decimal(value: Double): String = String.format("%.2f", value)
        override fun to2Decimal(value: Double, unit: String): String = "${to2Decimal(value)} $unit"
        override fun to3Decimal(value: Double): String = String.format("%.3f", value)
        override fun to3Decimal(value: Double, unit: String): String = "${to3Decimal(value)} $unit"
        override fun toPumpSupportedBolus(value: Double, bolusStep: Double): String = to2Decimal(value)
        override fun toPumpSupportedBolusWithUnits(value: Double, bolusStep: Double): String = to2Decimal(value)
        override fun toPumpSupportedBolusWithUnits(value: PumpInsulin, bolusStep: Double): String = to2Decimal(value.cU)
        override fun pumpSupportedBolusFormat(bolusStep: Double): NumberFormat = NumberFormat(minFractionDigits = 2)
    }

    /**
     * Every preference at the value a fresh install has, which is what a first v14 day would run on.
     *
     * [overrides] names the few keys this bench changes, by key name, so a run can ask "and what if
     * this one were on".
     */
    private fun defaultPreferences(config: Config): Preferences =
        Mockito.mock(Preferences::class.java, Answer { inv ->
            val key = inv.arguments.firstOrNull()
            val name = (key as? Enum<*>)?.name
            when (inv.method.name) {
                "get" -> config.overrides[name] ?: aimiSwitch(config, key, name) ?: when (key) {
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
                "getIfExists" -> config.overrides[name]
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

    /**
     * True for an AIMI mechanism when the run asks for all of them.
     *
     * The ones left out are not mechanisms of the dose: a pregnancy or honeymoon profile, the
     * cycle module, training a model, counting steps from a watch. Everything else that a fresh
     * install leaves off is switched on, which is the point of that run.
     */
    private fun aimiSwitch(config: Config, key: Any?, name: String?): Any? {
        if (!config.allAimiOn || key !is BooleanPreferenceKey || name == null) return null
        if (!name.startsWith("OApsAIMI")) return null
        val notADoseMechanism = listOf(
            "pregnancy", "honeymoon", "wcycle", "WCycle", "MLtraining", "StepsFromWatch", "Shadow", "night",
        ).any { name.contains(it) }
        return if (notADoseMechanism) null else true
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
