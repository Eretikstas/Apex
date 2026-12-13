// One observed output per input. The baseline is simulated, never read from a paired log.
private class Fit(private val useIsf: Boolean) {
    private var fits: Set<String>? = null
    private val streams = mutableSetOf<Int>()
    private var used = 0

    fun add(stream: Int, sample: Observation, predicted: Map<String, Observation>) {
        used++
        if (sample.cmd.effectFrom(predicted.getValue("base").cmd) != 0) streams.add(stream)
        fits = (fits ?: predicted.keys).filterTo(mutableSetOf()) { k ->
            val p = predicted.getValue(k)
            if (useIsf) sample.matches(p) else sample.cmd.effectFrom(p.cmd) == 0
        }
    }

    fun result(): String {
        val options = checkNotNull(fits)
        val a = streams.count { it < 12 }
        val b = streams.size - a
        val reason = when {
            options.isEmpty() -> "incompatible"
            a < 3 || b < 3 -> "weak"
            options.size != 1 -> "ambiguous"
            "/" in options.single() -> "pair"
            options.single() == "base" -> "unchanged"
            else -> "single"
        }
        val answer = if (reason == "single") options.single() else "hold"
        return "$used $a $b ${options.size} $answer $reason"
    }
}

private fun trace(s: Int, stream: Int, i: Int): Double {
    if (s == 0) return glucose(3, stream, i)
    val t = i.toDouble()
    val p = stream * 0.81 + s * 1.65
    val level = 100 + (stream % 6) * 17
    return level + (18 + stream % 5) * sin(t * (0.046 + s * 0.006) + p) +
        24 * cos(t * (0.011 + s * 0.002) - p) + 3.5 * sin(t * 0.21 + p) +
        (stream % 3) * cos(t * 0.63 - p)
}

private fun singleLog(s: Int) {
    val baseline = AisfWeights(min = 0.65)
    val variants = mapOf("base" to baseline) + arms.mapValues { shift(baseline, it.value) }
    val rivals = variants.toMutableMap()
    for ((k, a) in arms) for ((j, b) in arms) {
        if (a.setting.ordinal < b.setting.ordinal) rivals["$k/$j"] = shift(variants.getValue(k), b)
    }
    check(rivals.size == 129)
    val tests = listOf("cmd", "gap", "isf", "both").associateWith { mutableMapOf<String, Fit>() }
    val target = 100.0
    fun context(basal: Double, carbs: Double, now: Long): JSONObject {
        val profile = JSONObject().put("isf", 100.0).put("target", target).put("basal", basal).put("ic", 20.0)
        return JSONObject().put("prof", profile).put("carbs3h", carbs).put("cob", carbs)
            .put("lastCarb", if (carbs > 0) now - 20 * minute else 0L)
    }
    val tick = context(0.5, 0.0, 0L)
    for (stream in 0 until 24) {
        val filter = Filter()
        val history = (0..415).map { GV((10000L + it)*minute, trace(s, stream, it)) }
        for (i in 5..415 step 5) {
            val readings = history.subList(maxOf(0, i-360), i+1)
            val raw = readings.asReversed()
            val samples = raw.indices.step(5).take(72).map { j ->
                InMemoryGlucoseValue(timestamp = raw[j].timestamp, value = raw[j].value)
            }.toMutableList()
            filter.apply(samples)
            if (i < 60) continue
            val now = raw.first().timestamp
            val app = calculator.compute(samples, raw)
            val times = readings.map { it.timestamp }.toLongArray()
            val smoothed = samples.asReversed().map { GV(it.timestamp, requireNotNull(it.smoothed)) }
            val gs = requireNotNull(glucoseStatus(smoothed, smoothed.map { it.timestamp }.toLongArray(), now))
            check(listOf(app.glucose - gs.glucose, app.delta - gs.delta, app.shortAvgDelta - gs.shortAvgDelta,
                app.longAvgDelta - gs.longAvgDelta).all { abs(it) < 1e-8 })
            val points = Array(48) { k ->
                val t = now + k * 5 * minute
                IobTotal(time = t, iob = if (s == 0) 0.1 else 0.2 + 0.18 * sin(i * 0.03 + stream), activity = 0.001, lastBolusTime = 0L,
                    iobWithZeroTemp = IobTotal(time = t, iob = 0.0, activity = 0.0))
            }
            val chain = Chained(points, 0.0, 0.0, 0.0, 0.0, CurrentTemp(duration = 0, rate = 0.5, minutesrunning = 0))
            val observedStatus = GlucoseStatusAIMI(app.glucose, 0.0, app.delta, app.shortAvgDelta, app.longAvgDelta, app.date)
            val model = mutableMapOf<Double, Observation>()
            val reference = mutableMapOf<Double, Observation>()
            val predictions = rivals.mapValues { (_, w) ->
                val x = windowSens(readings, times, now, tick, weights = w, appSignal = gs)
                model.getOrPut(x) {
                    Observation(x, probeDecision(testTick(testEngine, tick, meta, now, chain, gs, true, x), chain.temp, 0.5))
                }
            }
            fun measure(x: Double, inputs: Chained = chain, ctx: JSONObject = tick, basal: Double = 0.5): Observation {
                val command = appTick(appEngine, ctx, meta, now, inputs, observedStatus, true, x)
                return Observation(x, probeDecision(command, inputs.temp, basal))
            }
            val cases = rivals.mapValues { (_, w) ->
                val x = Reference(w).evaluate(app, 100.0, target)
                reference.getOrPut(x) { measure(x) }
            }.toMutableMap()
            val base = cases.getValue("base")
            cases["carbs"] = measure(base.isf, ctx = context(0.5, 15.0, now))
            cases["basal"] = measure(base.isf, ctx = context(0.4, 0.0, now), basal = 0.4)
            val hidden = Chained(Array(points.size) { k -> points[k].copy(iob = 0.8) },
                chain.cur, chain.fut, chain.lag, chain.hist, chain.temp)
            cases["iob"] = measure(base.isf, hidden)
            for (k in arms.keys) {
                val sample = cases.getValue(k)
                cases["hidden:$k"] = if (i in 125..165) measure(sample.isf, hidden) else sample
                cases["switch:$k"] = if (stream < 12) base else sample
            }
            // Drop missing commands. After a sensor break discard the entire remaining
            // stream, so no retained prediction can use a reading from the gap.
            val missing = (i / 5 + stream + s) % 5 == 0 || (stream % 3 == 0 && i >= 210)
            for ((mode, fits) in tests) {
                if (missing && (mode == "gap" || mode == "both")) continue
                for ((name, obs) in cases) {
                    fits.getOrPut(name) { Fit(mode == "isf" || mode == "both") }.add(stream, obs, predictions)
                }
            }
        }
    }
    for ((mode, fits) in tests) for ((name, fit) in fits) println("$s $mode $name ${fit.result()}")
}

fun run() {
    for (s in 0..3) singleLog(s)
}
