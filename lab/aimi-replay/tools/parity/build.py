"""Generate an isolated Kotlin/JVM experiment from two exact source snapshots. See README.md."""
from argparse import ArgumentParser
from hashlib import sha1
from pathlib import Path
import re

HERE = Path(__file__).resolve().parent
LAB = HERE.parents[3]
APP = {
    "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt": "071a391f726f3e21e60b1b3a67b8c72ce7959dd3",
    "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt": "bc79bffeafa711bdefcfc7f70d64f48c445c3597",
    "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt": "c4b48934a7e32b5adb23cfd87a22f2d18c39f168",
    "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPS/DeltaCalculator.kt": "4157e6d0d212344019a1b6413a96c33921c1f74a",
    "core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/SmbIntervalGate.kt": "5e7319e579eff57ec7fe4eb9cd67ac646906655b",
    "plugins/smoothing/src/commonMain/kotlin/app/aaps/plugins/smoothing/UnscentedKalmanFilterPlugin.kt": "0c631b7b1470c6a76b7a2592f81d1a26feda7b37",
    "core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/GlucoseStatusAutoIsf.kt": "f9118b316d4624f0169ce875d51c0c43e5b3079f",
    "core/data/src/commonMain/kotlin/app/aaps/core/data/iob/InMemoryGlucoseValue.kt": "87dbf6faceeecaf0fb60b4fc12b44671a548a8f5"
}
REPLAY = {
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/GlucoseStatus.kt": "e0fdfe123b134788ead200b39f310da054f54843",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/GlucoseStatusSMB.kt": "73a62124fa7125b3472a20ce6a6cb832948dc127",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/CurrentTemp.kt": "381cb0d9a7d405184e35cd7b7cac5677a0fc5736",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/IobTotal.kt": "5d1d68eb0de1476ba00abfe0281e0b229e96454c",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/MealData.kt": "8c757b0a86e4e0ea318410d7bc861c994e8faa9d",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/OapsProfileAutoIsf.kt": "132c3604b1be2100db460a6d40ccbeed76788a93",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/Predictions.kt": "2975a6dcade7f7713c1c8cfd345803a13f00ba81",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/AutosensResult.kt": "a7f3dc84c57bc690547517c7fc6fb256f8c2af3a",
    "core/interfaces/src/main/kotlin/app/aaps/core/interfaces/aps/RT.kt": "eeaf1f682bc913cca4deb5cf912aabf9030d4aa3",
    "plugins/aps/src/test/kotlin/app/aaps/plugins/aps/openAPSAIMI/HistoryReplayTest.kt": "dcb72eeb460872c2ab311936d2f84bb9cdcf19a7",
    "plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt": "f400d3d102266e680880945f6d4466387c5e0c3d"
}


def pinned(root, manifest):
    result = {}
    for filename, expected in manifest.items():
        src = (root / filename).read_bytes()
        if sha1(b"blob %d\0" % len(src) + src).hexdigest() != expected:
            raise ValueError(f"Different source: {filename}")
        result[Path(filename).stem] = src.decode()
    return result


def part(text, start, end=None):
    a = text.index(start)
    return text[a:] if end is None else text[a:text.index(end, a)]


def lab_types(lab):
    for name in "GlucoseStatus GlucoseStatusSMB CurrentTemp IobTotal MealData OapsProfileAutoIsf Predictions AutosensResult RT".split():
        text = lab[name]
        body = part(text, ("interface " if name == "GlucoseStatus" else "data class ") + name)
        if name == "RT":
            body = body.split("\n) {")[0] + "\n)"
        yield re.sub(r"^\s*@(Serializable|Transient).*?$", "", body, flags=re.M)


def app_status(a):
    # Independent reference, fixed trusted one-minute sensor, raw parabola, no temporary targets.
    src = a["GlucoseStatusCalculatorAutoIsf"]
    yield part(a["InMemoryGlucoseValue"], "data class InMemoryGlucoseValue")
    yield part(a["GlucoseStatusAutoIsf"], "data class GlucoseStatusAutoIsf")
    yield part(a["DeltaCalculator"], "class DeltaCalculator(")
    yield """class AppStatus {
        private val deltaCalculator = DeltaCalculator(aapsLogger)
        fun compute(data: MutableList<InMemoryGlucoseValue>, orig: List<GV>): GlucoseStatusAutoIsf {
            check(data.size >= 2 && orig.size >= 3)
            val now = data.first()
            val nowDate = now.timestamp
            val nowValue = now.value
            val useRawFit = true
            val fslMinDur = 10
            val fitSource = orig.map { it.timestamp to it.value }
            val sizeRecords = fitSource.size
    """
    yield part(src, "        val deltaResult =", '        aapsLogger.debug(LTag.GLUCOSE, "BgReadings')
    yield part(src, "        if (sizeRecords > 3)", "    companion object")
    yield "}"


def filter_code(a):
    src = a["UnscentedKalmanFilterPlugin"]
    yield """class Filter {
        private fun loadPersistedParameters() {}
        private fun savePersistedParameters() {}
        fun apply(data: MutableList<InMemoryGlucoseValue>) = smoothInternal(data, learn = true)
    """
    yield part(src, "    private val n = 2", "    override suspend fun onStart").replace(
        "    private var scope: CoroutineScope? = null", "")
    yield part(src, "    private fun shouldResetLearning", "    override fun smooth(")
    yield part(src, "    private fun findDataSegments", "private fun Double.fmt(")
    yield "private fun Double.fmt(decimals: Int) = toString()"
    yield part(src, "private const val DENSE_CADENCE_MAX_MINUTES")


def generate(app, single_log=False, ranges=False):
    a = pinned(app, APP)
    lab = pinned(LAB, REPLAY)
    replay = lab["HistoryReplayTest"]
    yield (HERE / "adapters.kt").read_text()
    yield from lab_types(lab)
    yield from app_status(a)
    yield from filter_code(a)
    yield part(a["SmbIntervalGate"], "object SmbIntervalGate")
    engine = part(lab["DetermineBasalAutoISF"], "class DetermineBasalAutoISF").replace("@Inject constructor", "constructor")
    yield engine
    # In a disposable second test class, replace only the line under investigation.
    # This never patches either checkout or the primary replay.
    def low_temp(body):
        line, = [l for l in body.splitlines() if l.strip().startswith("smbLowTempReq = round(")]
        return line
    changed = engine.replace(low_temp(engine), low_temp(a["DetermineBasalAutoISF"]))
    yield changed.replace("class DetermineBasalAutoISF ", "class TestEngine ")
    yield part(a["DetermineBasalAutoISF"], "class DetermineBasalAutoISF").replace(
        "class DetermineBasalAutoISF(", "class AppEngine(").replace(
        "Instant.fromEpochMilliseconds(rT.deliverAt!!).toLocalDateTime(TimeZone.currentSystemDefault()).minute",
        "Instant.ofEpochMilli(rT.deliverAt!!).atZone(ZoneId.of(\"UTC\")).minute")
    yield "class Experiment { private val minute = 60000L"
    yield part(replay, "    private data class AisfWeights", "    private var aw") + "    private var aw = AisfWeights()"
    yield part(replay, "    private enum class WeightProbe", "    private data class WeightFrame")
    yield part(replay, "    private fun probeDecision(", "    private fun observeWeightTrace(")
    yield part(replay, "    private fun glucoseStatus(", "    private fun prevNowOf")
    yield part(replay, "    private fun autoIsf321Sens(", "    private fun chainedInputs")
    # Change just the duration lookback in the experimental copy. Fit still stops at 47 min.
    calc = part(replay, "    private fun autoIsf321Sens(", "    private fun aisfInterpolate(")
    assert calc.count("<= 60 * minute") == 1
    yield calc.replace("autoIsf321Sens(", "windowSens(").replace("<= 60 * minute", "<= 360 * minute")
    tick = part(replay, "    private fun runTickAutoIsf(", "    /** More loop cycles")
    yield tick
    yield tick.replace("runTickAutoIsf(", "testTick(").replace("det: DetermineBasalAutoISF", "det: TestEngine")
    yield tick.replace("runTickAutoIsf(", "appTick(").replace("det: DetermineBasalAutoISF", "det: AppEngine").replace(
        "auto_isf_consoleError =", 'activity_consoleLog = "", auto_isf_consoleError =')
    plugin = a["OpenAPSAutoISFPlugin"]
    yield (HERE / "weight_context.kt").read_text()
    yield part(plugin, "    fun round(value: Double, digits: Int): Double {", "    fun convert_bg(")
    yield """fun evaluate(glucose_status: GlucoseStatusAutoIsf, sens: Double, target_bg: Double): Double {
        val sensitivityRatio = 1.0
        val exerciseModeActive = false
        val resistanceModeActive = false
        val stepActivityDetected = false
        val stepInactivityDetected = false"""
    yield part(plugin, "        val dura05: Double", "    fun loop_smb(")
    yield "}"
    bench = (HERE / "experiment.kt").read_text()
    if single_log or ranges:
        yield part(bench, "private data class Observation", "private class Evidence")
        yield part(bench, "private val arms", "private val modes")
        yield part(bench, "private val appEngine", "private fun series(")
        log = (HERE / "single_log.kt").read_text()
        if ranges:
            yield (HERE / "ranges.kt").read_text()
            yield part(log, "private fun trace(", "fun run()").replace(
                "private fun singleLog(s: Int)", "private fun rangeLog(s: Int)")
        else:
            yield log
    else:
        yield bench
    yield "}\nfun main() = Experiment().run()"


if __name__ == "__main__":
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("app", type=Path)
    mode = cli.add_mutually_exclusive_group()
    mode.add_argument("--single-log", action="store_true")
    mode.add_argument("--ranges", action="store_true")
    args = cli.parse_args()
    print("\n".join(generate(args.app, args.single_log, args.ranges)))
