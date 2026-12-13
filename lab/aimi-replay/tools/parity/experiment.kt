// Scripted inputs only. No actuation, real records, therapy suggestions or outcome model.
private data class Observation(val isf: Double, val cmd: ProbeDecision) {
    init {
        check(isf.isFinite() && isf > 0 && cmd.smb.isFinite() && cmd.smb >= 0 && cmd.nextBasal.isFinite() && cmd.nextBasal >= 0)
    }
    fun matches(other: Observation) = abs(isf-other.isf) <= 1e-8 && cmd.effectFrom(other.cmd) == 0
}

private class Evidence(private val commandOnly: Boolean) {
    var visible = 0
    private var ticks = 0
    val support = mutableSetOf<Int>()
    // Require one label fitting the whole paired record, including masked decisions.
    private var remaining: Set<String>? = null
    private fun same(a: Observation, b: Observation) =
        if (commandOnly) a.cmd.effectFrom(b.cmd) == 0 else a.matches(b)

    fun observe(stream: Int, ref: Observation, sample: Observation, candidates: Map<String, Observation>): String? {
        check(ticks / 72 == stream)
        ticks++
        val affected = sample.cmd.effectFrom(ref.cmd) != 0
        if (affected) visible++
        val baseMatches = same(ref, candidates.getValue("base"))
        val pool = remaining ?: candidates.keys
        remaining = if (!baseMatches) emptySet() else pool.filterTo(mutableSetOf()) { k ->
            k != "base" && same(sample, candidates.getValue(k))
        }
        if (affected) support.add(stream)
        if (!affected || !baseMatches) return null
        return candidates.entries.singleOrNull { (k, v) -> k != "base" && same(sample, v) }?.key
    }

    fun reason(): String {
        check(ticks == 24 * 72)
        val fits = checkNotNull(remaining)
        return when {
            support.size < 3 -> "weak"
            fits.isEmpty() -> "incompatible"
            fits.size > 1 -> "ambiguous"
            "/" in fits.single() -> "pair"
            else -> "single"
        }
    }

    fun verdict() = if (reason() == "single") checkNotNull(remaining).single() else "hold"
}

// Ground truth is used only for scoring the optional one-tick diagnostic.
private class Score(commandOnly: Boolean) {
    val evidence = Evidence(commandOnly)
    var correct = 0
    var wrong = 0
    fun add(stream: Int, truth: String, ref: Observation, sample: Observation, candidates: Map<String, Observation>) {
        val guess = evidence.observe(stream, ref, sample, candidates) ?: return
        if (guess == truth) correct++ else wrong++
    }
}

private val arms = WeightProbe.entries.flatMap { k ->
    listOf(-1, 1).map { sign -> (k.name + if (sign > 0) "+" else "-") to ProbeChange(k, sign > 0) }
}.toMap()

private fun shift(w: AisfWeights, move: ProbeChange): AisfWeights {
    val k = move.setting
    val value = k.value(w) + (if (move.up) 1 else -1) * k.step
    check(value in k.bounds)
    return k.set(w, value)
}

private val modes = listOf("legacy", "shadow", "aligned", "isolated", "commands", "rivals", "strict")
private val appEngine = AppEngine(ProfileUtil(), Preferences())
private val testEngine = TestEngine(ProfileUtil())
private val labEngine = DetermineBasalAutoISF(ProfileUtil())
private val calculator = AppStatus()
private val meta = JSONObject().put("maxIob", 3.0).put("maxBasal", 4.0)
    .put("smbInterval", 5).put("maxSmbMin", 45).put("maxUamSmbMin", 45).put("lgs", 65.0)

private fun glucose(series: Int, stream: Int, i: Int): Double {
    val x = i.toDouble()
    val phase = stream * 0.79 + series * 1.71
    val level = 90 + (stream % 6) * 13.0 + series * 2
    val a = if (stream < 6) 1.1 else 18.0 + 1.5 * (stream % 4)
    val wave = a * sin(x * Math.PI / (55 + 12 * series) + phase)
    val jitter = if (stream < 6) 0.15 else listOf(0.0, 0.6, 2.0, 5.0)[stream % 4]
    if (series == 3) {
        // Fresh fixed profile. No artificial variation of clamping weights across streams.
        return 121 + 18 * sin(0.055 * x + phase) + 22 * cos(0.014 * x - phase) +
            3.2 * sin(0.23 * x + 0.3 * stream) + 1.3 * cos(0.56 * x - phase)
    }
    if (series == 2) {
        val drift = 2.0 * sin(0.021 * x + phase)
        val broad = if (stream < 6) 0.3 else 15.0 + stream % 7
        return level + drift + broad * cos(0.067 * x + 1.4 * phase) +
            jitter * (0.6 * cos(0.81 * x + phase) + 0.4 * sin(0.27 * x - phase))
    }
    return level + wave + jitter * sin(x * (0.61 - 0.18 * series) + phase)
}

private fun series(s: Int) {
    val stats = sortedMapOf<String, Int>()
    fun count(key: String) { stats[key] = (stats[key] ?: 0) + 1 }
    val tests = modes.associateWith { mutableMapOf<String, Score>() }
    for (stream in 0 until 24) {
        val filter = Filter()
        val normal = AisfWeights(min = 0.65)
        val baseline = if (s == 3) normal else when (stream % 4) {
            2 -> normal.copy(lower = 1.7, min = 0.80)
            3 -> normal.copy(higher = 0.50, max = 1.10)
            else -> normal
        }
        val variants = mapOf("base" to baseline) + arms.mapValues { shift(baseline, it.value) }
        val rivals = variants.toMutableMap()
        for ((key, a) in arms) for ((other, b) in arms) {
            if (a.setting.ordinal < b.setting.ordinal) {
                rivals["$key/$other"] = shift(variants.getValue(key), b)
            }
        }
        check(rivals.size == 129)
        val target = if (s != 3 && stream % 4 == 2) 130.0 else 100.0
        val profile = JSONObject().put("isf", 100.0).put("target", target).put("basal", 0.5).put("ic", 20.0)
        val tick = JSONObject().put("prof", profile).put("carbs3h", 0.0).put("cob", 0.0).put("lastCarb", 0L)
        val history = (0..415).map { GV((10000L + it)*minute, glucose(s, stream, it)) }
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
            count("cycles")
            if (app.duraISFminutes > 60) count("long")
            val points = Array(48) { k ->
                val t = now + k * 5 * minute
                IobTotal(time = t, iob = 0.1, activity = 0.001, lastBolusTime = 0L,
                    iobWithZeroTemp = IobTotal(time = t, iob = 0.0, activity = 0.0))
            }
            val chain = Chained(points, 0.0, 0.0, 0.0, 0.0, CurrentTemp(duration = 0, rate = 0.5, minutesrunning = 0))
            val observedStatus = GlucoseStatusAIMI(app.glucose, 0.0, app.delta, app.shortAvgDelta, app.longAvgDelta, app.date)
            val isolatedCache = mutableMapOf<Double, Observation>()
            fun isolated(x: Double) = isolatedCache.getOrPut(x) {
                Observation(x, probeDecision(testTick(testEngine, tick, meta, now, chain, gs, true, x), chain.temp, 0.5))
            }
            val referenceCache = mutableMapOf<Double, Observation>()
            val testCache = mutableMapOf<Double, Observation>()
            fun measured(x: Double) = referenceCache.getOrPut(x) {
                Observation(x, probeDecision(appTick(appEngine, tick, meta, now, chain, observedStatus, true, x), chain.temp, 0.5))
            }
            fun replay(x: Double) = testCache.getOrPut(x) {
                Observation(x, probeDecision(runTickAutoIsf(labEngine, tick, meta, now, chain, gs, true, x), chain.temp, 0.5))
            }
            val measured = rivals.mapValues { measured(Reference(it.value).evaluate(app, 100.0, target)) }
            val ref = measured.getValue("base")
            fun otherContext(basal: Double, carbs: Double): Observation {
                val p = JSONObject().put("isf", 100.0).put("target", target).put("basal", basal).put("ic", 20.0)
                val context = JSONObject().put("prof", p).put("carbs3h", carbs).put("cob", carbs)
                    .put("lastCarb", if (carbs > 0) now-20*minute else 0L)
                val cmd = appTick(appEngine, context, meta, now, chain, observedStatus, true, ref.isf)
                return Observation(ref.isf, probeDecision(cmd, chain.temp, basal))
            }
            val differentIob = Chained(Array(points.size) { k -> points[k].copy(iob = 0.8) },
                chain.cur, chain.fut, chain.lag, chain.hist, chain.temp)
            val iobOnly = appTick(appEngine, tick, meta, now, differentIob, observedStatus, true, ref.isf)
            val cases = measured + mapOf("basal" to otherContext(0.4, 0.0), "carbs" to otherContext(0.5, 15.0),
                "iob" to Observation(ref.isf, probeDecision(iobOnly, chain.temp, 0.5)))
            val predictions = rivals.mapValues { (_, w) ->
                isolated(windowSens(readings, times, now, tick, weights = w, appSignal = gs))
            }
            for ((label, obs) in measured) {
                if ("/" !in label) continue
                count("pairs-tested")
                if (!predictions.getValue(label).matches(obs)) count("pairs-different")
            }
            val singles = predictions.filterKeys { it in variants }
            for (mode in modes) {
                val proposed = when (mode) {
                    "isolated", "commands" -> singles
                    "rivals", "strict" -> predictions
                    else -> variants.mapValues { (_, w) ->
                        val x = when (mode) {
                            "legacy" -> autoIsf321Sens(readings, times, now, tick, weights = w)
                            "shadow" -> autoIsf321Sens(readings, times, now, tick, weights = w, appSignal = gs)
                            else -> windowSens(readings, times, now, tick, weights = w, appSignal = gs)
                        }
                        replay(x)
                    }
                }
                for ((name, obs) in cases) {
                    if ("/" in name && mode in listOf("legacy", "shadow", "aligned")) continue
                    if (name in variants) {
                        val prediction = proposed.getValue(name)
                        count("$mode-tested")
                        if (abs(prediction.isf-obs.isf) > 1e-8) {
                            count("$mode-isf")
                            if (app.duraISFminutes > 60) count("$mode-long")
                        }
                        if (prediction.cmd.effectFrom(obs.cmd) != 0) count("$mode-cmd")
                    }
                    tests.getValue(mode).getOrPut(name) { Score(mode == "commands" || mode == "strict") }.add(stream, name, ref, obs, proposed)
                }
            }
        }
    }
    check(stats["cycles"] == 1728)
    println("series $s " + stats.entries.joinToString(" ") { "${it.key}=${it.value}" })
    for ((mode, result) in tests) for ((label, score) in result) {
        val evidence = score.evidence
        println("arm $s $mode $label ${evidence.visible} ${score.correct} ${score.wrong} ${evidence.support.size} ${evidence.verdict()} ${evidence.reason()}")
    }
}

fun run() {
    series(0)
    series(1)
    series(2)
    series(3)
}
