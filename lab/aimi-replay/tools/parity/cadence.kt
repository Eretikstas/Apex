            val predict = windowSens(readings, times, now, tick, appSignal = gs)
            val model = mutableMapOf<Double, Result>()
            val reference = mutableMapOf<Double, Result>()
            fun measured(x: Double, input: Chained = chain, ctx: JSONObject = tick, basal: Double = 0.5,
                         status: GlucoseStatusAIMI = observedStatus): Result {
                val out = appTick(appEngine, ctx, meta, now, input, status, true, x)
                return Result(x, probeDecision(out, input.temp, basal), out.duration, out.rate)
            }
            val predictions = rivals.mapValues { (_, w) ->
                val x = predict(w)
                model.getOrPut(x) {
                    val out = testTick(testEngine, tick, meta, now, chain, gs, true, x)
                    Result(x, probeDecision(out, chain.temp, 0.5), out.duration, out.rate)
                }
            }
            val cases = rivals.mapValues { (label, w) ->
                val x = Reference(w).evaluate(app, 100.0, target)
                reference.getOrPut(x) { measured(x) }.also {
                    check(it.same(predictions.getValue(label))) { "parity $cadence $s $stream $i $label" }
                }
            }.toMutableMap()
            val base = cases.getValue("base")
            cases["carbs"] = measured(base.isf, ctx = context(0.5, 15.0, now))
            cases["basal"] = measured(base.isf, ctx = context(0.4, 0.0, now), basal = 0.4)
            fun altered(change: (IobTotal) -> IobTotal) = Chained(Array(points.size) { change(points[it]) },
                chain.cur, chain.fut, chain.lag, chain.hist, chain.temp)
            val hidden = altered { it.copy(iob = 0.8) }
            val activity = altered { it.copy(activity = 0.003) }
            cases["iob"] = measured(base.isf, hidden)
            cases["activity"] = measured(base.isf, activity)
            cases["offset"] = measured(base.isf, status = observedStatus.copy(glucose = app.glucose + 12.0))
            cases["drift"] = measured(base.isf * 1.09)
            for (name in arms.keys) {
                val sample = cases.getValue(name)
                cases["hidden:$name"] = if (i in 125..165) measured(sample.isf, hidden) else sample
                cases["switch:$name"] = if (stream < 12) base else sample
            }
            for ((name, obs) in cases) {
                val pair = tests.getOrPut(name) { Array(2) { Fit(rivals.keys.toMutableSet()) } }
                pair[stream / 12].add(stream, obs, predictions)
            }
        }
    }
    for ((name, pair) in tests) println("$cadence $s $name ${pair[0].encode()} ${pair[1].encode()}")
}

private var cadence = 5
private data class Result(val isf: Double, val cmd: ProbeDecision, val duration: Int?, val rate: Double?) {
    init {
        check(isf.isFinite() && isf > 0 && cmd.smb.isFinite() && cmd.nextBasal.isFinite())
        check(rate == null || rate.isFinite())
    }
    fun same(other: Result) = abs(isf-other.isf) <= 1e-8 && cmd.effectFrom(other.cmd) == 0 &&
        duration == other.duration && rate == other.rate
}

private class Fit(val choices: MutableSet<String>) {
    var ticks = 0
    var changed = 0
    var short = 0
    var full = 0
    val projected = mutableSetOf<Int>()
    val extended = mutableSetOf<Int>()
    fun add(stream: Int, obs: Result, predictions: Map<String, Result>) {
        val base = predictions.getValue("base")
        ticks++
        if (abs(obs.isf - base.isf) > 1e-8) changed++
        val visible = obs.cmd.effectFrom(base.cmd) != 0
        if (visible) { short++; projected.add(stream) }
        if (visible || obs.duration != base.duration || obs.rate != base.rate) { full++; extended.add(stream) }
        choices.removeAll { !obs.same(predictions.getValue(it)) }
    }
    fun encode(): String {
        val options = choices.sorted().joinToString(",").ifEmpty { "." }
        return "$ticks:$changed:$short:$full:${projected.size}:${extended.size}:$options"
    }
}

fun run(args: Array<String>) {
    val steps = if (args.isEmpty()) listOf(5, 3, 4, 2, 1) else args.map { it.toInt() }
    for (step in steps) {
        require(step in 1..5)
        cadence = step
        for (s in 12..19) singleLog(s)
    }
}
