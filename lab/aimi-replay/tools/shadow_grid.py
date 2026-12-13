"""Generate an isolated Kotlin test in a disposable checkout, with no simulator or patient inputs.

Run python3 lab/aimi-replay/tools/shadow_grid.py | git apply
from the disposable checkout root, then:
./gradlew :plugins:aps:testFullDebugUnitTest --tests '*HistoryReplayTest.shadowGrid' --info
Only the test class in that disposable checkout is modified. Do not commit generated code.
"""
from difflib import unified_diff
from pathlib import Path

SOURCE = Path("plugins/aps/src/test/kotlin/app/aaps/plugins/aps/openAPSAIMI/HistoryReplayTest.kt")


def fixture(source):
    start = source.index("    fun `all eight replay settings")
    setup = source[source.index("        val times = LongArray(62)", start):source.index("        for ((key, case)", start)]
    assert setup.count("DetermineBasalAutoISF(") == 1
    return """
    @Test
    fun shadowGrid() {
""" + setup + """
        val counts = sortedMapOf<String, Int>()
        fun add(key: String) { counts[key] = (counts[key] ?: 0) + 1 }
        val tick = JSONObject()
            .put("prof", JSONObject().put("isf", 100.0).put("target", 100.0).put("basal", 0.5).put("ic", 20.0))
            .put("carbs3h", 0.0).put("cob", 0.0).put("lastCarb", 0L)
        val original = AisfWeights(min = 0.65)
        val variants = mutableListOf("base" to original)
        for (setting in WeightProbe.entries) for (sign in listOf(-1, 1)) {
            val value = setting.value(original) + sign * setting.step
            check(value in setting.bounds)
            variants.add(setting.name to setting.set(original, value))
        }
        for (bg in 80..180 step 2) for (slope in -4..4) for (curve in listOf(-0.2, 0.0, 0.2, 0.6)) {
            val readings = times.map {
                val x = (it - now) / (5.0 * minute)
                GV(timestamp = it, raw = null, value = bg + slope * x + curve * x * x,
                    trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
            }
            if (readings.any { it.value !in 40.0..400.0 }) continue
            val delta = bg - readings[readings.size - 6].value
            val short = (bg - readings[readings.size - 16].value) / 3.0
            val gs = GlucoseStatusAIMI(glucose = bg.toDouble(), noise = 0.0, delta = delta,
                shortAvgDelta = short, longAvgDelta = short, date = now)
            val aligned = GlucoseStatusAIMI(glucose = bg.toDouble(), noise = 0.0, delta = delta,
                shortAvgDelta = delta, longAvgDelta = short, date = now)
            fun cmd(isf: Double) = probeDecision(
                runTickAutoIsf(engine, tick, meta, now, chain, gs, true, liveVs = isf), chain.temp, 0.5)
            for ((variant, weights) in variants) {
                var brake = false
                val raw = autoIsf321Sens(readings, times, now, tick, weights = weights, onLegacyBrake = { brake = true })
                if (brake) { add("legacy"); continue }
                val rounded = Math.round(raw * 10.0) / 10.0
                val same = autoIsf321Sens(readings, times, now, tick, weights = weights, appSignal = aligned)
                val full = autoIsf321Sens(readings, times, now, tick, weights = weights, appSignal = gs)
                val base = cmd(raw)
                check(base.effectFrom(cmd(raw)) == 0)
                val r = cmd(rounded)
                val a = cmd(same)
                val b = cmd(full)
                add("eligible")
                add("$variant-eligible")
                if (r.effectFrom(base) != 0) add("roundStep")
                if (a.effectFrom(r) != 0) add("otherStep")
                if (b.effectFrom(a) != 0) add("shortStep")
                if (b.effectFrom(base) != 0) {
                    add("mismatch")
                    add("$variant-mismatch")
                    if (b.effectFrom(r) != 0) add("$variant-residual")
                    if (b.effectFrom(r) == 0) add("matchedByRounding")
                    if (kotlin.math.abs(b.smb - base.smb) > 1e-8) add("smb")
                    if (kotlin.math.abs(b.nextBasal - base.nextBasal) > 1e-8) add("basal")
                }
            }
        }
        check(counts.getValue("eligible") == 17 * counts.getValue("base-eligible"))
        check(counts.getValue("base-mismatch") > 0)
        println("Shadow grid: $counts")
    }
"""


if __name__ == "__main__":
    text = SOURCE.read_text()
    if "fun shadowGrid()" in text:
        raise SystemExit("Test already present")
    marker = "    @Test\n    fun `all eight replay settings"
    assert text.count(marker) == 1
    candidate = text.replace(marker, fixture(text) + "\n" + marker)
    print("".join(unified_diff(text.splitlines(True), candidate.splitlines(True),
                               fromfile=f"a/{SOURCE}", tofile=f"b/{SOURCE}")), end="")
