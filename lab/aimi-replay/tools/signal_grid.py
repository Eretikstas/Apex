"""Generate an optional synthetic test patch. No app, profile or simulator changes.

In an isolated checkout run python3 lab/aimi-replay/tools/signal_grid.py | git apply
then ./gradlew :plugins:aps:testFullDebugUnitTest --tests '*HistoryReplayTest.signal*' --info
"""
from difflib import unified_diff

import shadow_grid


def fixture(source, replicate=False):
    shared = shadow_grid.fixture(source).split("        for (bg in 80..180")[0]
    shared = shared.replace("shadowGrid()", "signalGrid()").replace("LongArray(62)", "LongArray(356)")
    assert "LongArray(356)" in shared
    generated = shared + """
        for (level in 85..155 step 10) for (phase in 0..17) for (noise in listOf(0, 2, 5, 9)) {
            val readings = times.mapIndexed { i, t ->
                val x = i - times.lastIndex
                val wave = kotlin.math.sin(phase * Math.PI / 9 + x * Math.PI / 60)
                val jitter = kotlin.math.sin(0.61 * i + phase) * noise
                GV(timestamp = t, raw = null, value = level + 18.0 * wave + jitter,
                    trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
            }
            // Like synthetic(), feed UKF only past five-minute samples, newest first.
            // Reset the filter between independent curves.
            val raw5 = readings.filterIndexed { i, _ -> (times.lastIndex - i) % 5 == 0 }
            val list = raw5.asReversed().map { InMemoryGlucoseValue(timestamp = it.timestamp, value = it.value) }.toMutableList()
            val ukf = UnscentedKalmanFilterPlugin(mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), mockk(relaxed = true))
            runBlocking { ukf.smooth(list) }
            val filtered = list.asReversed().map { x ->
                GV(timestamp = x.timestamp, raw = null, value = requireNotNull(x.smoothed),
                    trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
            }
            val times5 = raw5.map { it.timestamp }.toLongArray()
            val rawStatus = requireNotNull(glucoseStatus(raw5, times5, now))
            val gs = requireNotNull(glucoseStatus(filtered, times5, now))
            val delta = readings.last().value - readings[readings.lastIndex-5].value
            check(kotlin.math.abs(delta - rawStatus.delta) < 1e-8)
            val cache = mutableMapOf<Double, ProbeDecision>()
            fun cmd(isf: Double) = cache.getOrPut(isf) {
                probeDecision(runTickAutoIsf(engine, tick, meta, now, chain, gs, true, liveVs = isf), chain.temp, 0.5)
            }
            for ((variant, weights) in variants) {
                var brake = false
                val baseline = autoIsf321Sens(readings, times, now, tick, weights = weights, onLegacyBrake = { brake = true })
                if (brake) { add("legacy"); continue }
                val raw = cmd(baseline)
                val rounded = cmd(Math.round(baseline * 10.0) / 10.0)
                // Leave the parabola, duration history and downstream decision inputs fixed.
                // Only change which inputs enter the parallel sensitivity calculation.
                fun alternative(g: Double, d: Double, short: Double): ProbeDecision {
                    val signal = GlucoseStatusAIMI(glucose = g, noise = 0.0, delta = d,
                        shortAvgDelta = short, longAvgDelta = gs.longAvgDelta, date = now)
                    return cmd(autoIsf321Sens(readings, times, now, tick, weights = weights, appSignal = signal))
                }
                val full = alternative(gs.glucose, gs.delta, gs.shortAvgDelta)
                val original = alternative(rawStatus.glucose, delta, delta)
                val signals = mapOf(
                    "round" to rounded,
                    "aligned" to original,
                    "rawFive" to alternative(rawStatus.glucose, delta, rawStatus.shortAvgDelta),
                    "rawGlucose" to alternative(rawStatus.glucose, gs.delta, gs.shortAvgDelta),
                    "rawDelta" to alternative(gs.glucose, delta, gs.shortAvgDelta),
                    "rawShort" to alternative(gs.glucose, gs.delta, rawStatus.shortAvgDelta)
                )
                add("tested")
                val differs = raw.effectFrom(full) != 0
                if (differs) {
                    add("mismatch")
                    add("$variant-mismatch")
                    add("noise$noise-mismatch")
                }
                for ((name, value) in signals) {
                    val still = raw.effectFrom(value) != 0
                    if (differs && !still) add("$name-resolved")
                    if (!differs && still) add("$name-introduced")
                    if (still) add("$name-residual")
                }
                if (differs && rounded.effectFrom(full) == 0) add("roundReproduced")
            }
        }
        check(counts.getValue("tested") + (counts["legacy"] ?: 0) == 9792)
        println("Signal grid: $counts")
    }
"""


    if not replicate:
        return generated
    return (generated.replace('signalGrid()', 'signalReplication()')
            .replace('85..155', '90..160')
            .replace('phase * Math.PI / 9 + x * Math.PI / 60', '(phase + 0.5) * Math.PI / 9 + x * Math.PI / 85')
            .replace('0.61 * i + phase', '0.37 * i + 0.83 * phase + 1.0')
            .replace('level + 18.0', 'level + 23.0')
            .replace('Signal grid:', 'Signal replication:'))


if __name__ == "__main__":
    path = shadow_grid.SOURCE
    source = path.read_text()
    marker = "    @Test\n    fun `all eight replay settings"
    if source.count(marker) != 1 or any(x in source for x in ("fun signalGrid()", "fun signalReplication()")):
        raise SystemExit("Unexpected source")
    new = source.replace(marker, fixture(source) + fixture(source, True) + "\n" + marker)
    print("".join(unified_diff(source.splitlines(True), new.splitlines(True),
                               fromfile=f"a/{path}", tofile=f"b/{path}")), end="")
