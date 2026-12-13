    val calculator = AppStatus()
    fun profile(w: AisfWeights) = p.copy(
        bgAccel_ISF_weight=w.acce, bgBrake_ISF_weight=w.brake,
        pp_ISF_weight=w.pp, dura_ISF_weight=w.dura, lower_ISFrange_weight=w.lower,
        higher_ISFrange_weight=w.higher, autoISF_min=w.min, autoISF_max=w.max)
    val base = profile(baseline)
    val changed = listOf("PP+/LOWER+", "PP+/LOWER-", "PP-/LOWER+", "PP-/LOWER-")
    val names = arms.keys + changed
    val times = (60..419 step cadence).map { (10000L+it)*minute }
    val supports = arms.keys.associateWith { 0 }.toMutableMap()
    var rejected = 0
    var stale = 0
    var compared = 0
    for (stream in 0 until 24) {
        val filter = Filter()
        val history = (0..419).map { GV((10000L + it)*minute, trace(s, stream, it)) }
        val logs = names.associateWith { mutableListOf<ProfileRow>() }
        for (i in ((5 + cadence - 1) / cadence * cadence)..419 step cadence) {
            val raw = history.subList(maxOf(0, i-360), i+1).asReversed()
            val samples = raw.indices.step(5).take(72).map { j ->
                InMemoryGlucoseValue(timestamp = raw[j].timestamp, value = raw[j].value)
            }.toMutableList()
            filter.apply(samples)
            if (i < 60) continue
            val app = calculator.compute(samples, raw)
            for (name in names) {
                val w = rivals.getValue(name)
                val run = Logged(w)
                check(run.evaluate(app,100.0,100.0) == Reference(w).evaluate(app,100.0,100.0))
                val row = profile(w)
                val log = logs.getValue(name)
                row.cycleEvidence = run.reads.finish(row, 1, log.size+1L, raw.first().timestamp, false)
                log.add(row)
                compared++
            }
        }
        for ((key, move) in arms) {
            val log = logs.getValue(key)
            check(stableAutoIsfWindow(log, times))
            val field = AutoIsfField.valueOf(move.setting.name)
            if (compatibleAutoIsfChange(base, log, times, field, move.up)) {
                supports[key] = supports.getValue(key)+1
            }
        }
        if (stream !in listOf(0,7,13,23)) continue
        for (pair in changed) for (first in pair.split("/")) {
            val single = logs.getValue(first)
            val actual = logs.getValue(pair)
            val mixed = single.mapIndexed { i, row -> if (60+i*cadence in 180..209) actual[i] else row }
            val old = single.mapIndexed { i, row -> row.copy(cycleEvidence = mixed[i].cycleEvidence) }
            if (!stableAutoIsfWindow(mixed,times)) rejected++
            if (!stableAutoIsfWindow(old,times)) stale++
        }
    }
    println("$cadence $s $compared $rejected $stale " + supports.entries.joinToString(" ") { "${it.key}=${it.value}" })
}
private var cadence = 5
fun run() {
    for (m in listOf(3,5,4,2,1)) {
        cadence = m
        for (s in 12..19) singleLog(s)
    }
}
}
fun main() {
    AutoIsfCycleTest().cycleEvidence()
    Journal().run()
}
