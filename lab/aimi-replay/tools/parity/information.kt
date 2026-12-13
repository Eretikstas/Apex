            val values = rivals.mapValues { predict(it.value) }
            val observed = names.associateWith { key ->
                val x = Reference(rivals.getValue(key)).evaluate(app, 100.0, target)
                check(x.isFinite() && x > 0 && abs(values.getValue(key) - x) <= 1e-8)
                x
            }
            val cache = mutableMapOf<Double, Result>()
            fun measured(x: Double) = cache.getOrPut(x) {
                val out = appTick(appEngine, tick, meta, now, chain, observedStatus, true, x)
                Result(x, probeDecision(out, chain.temp, 0.5), out.duration, out.rate)
            }
            val ref = observed.getValue("base")
            fun record(name: String, x: Double) {
                val f = tests.getOrPut(name) { Array(2) { Fit(rivals.keys.toMutableSet()) } }[stream/12]
                f.ticks++
                f.choices.removeAll { abs(values.getValue(it) - x) > 1e-8 }
                if (abs(x - ref) <= 1e-8) return
                f.changed++
                val a = measured(x)
                val b = measured(ref)
                if (a.cmd.effectFrom(b.cmd) != 0 || a.duration != b.duration || a.rate != b.rate) {
                    f.full++
                    f.streams.add(stream)
                }
            }
            for ((name,x) in observed) record(name,x)
            for (p in pp) for (l in lower) for (first in listOf(p,l)) {
                val other = if (first == p) l else p
                val pair = observed.getValue("$p/$l")
                val single = observed.getValue(first)
                for (j in listOf(0,7,13,23)) {
                    record("rare:$j:$first:$other", if (i in 180..209 && stream == j) pair else single)
                }
            }
        }
    }
    for ((name,pair) in tests) println("$design $cadence $s $name ${pair[0].encode()} ${pair[1].encode()}")
}
private val pp = listOf("PP+", "PP-")
private val lower = listOf("LOWER+", "LOWER-")
private val singles = lower + pp
private val names = listOf("base") + singles + pp.flatMap { p -> lower.map { l -> "$p/$l" } }
private class Fit(val choices: MutableSet<String>) {
    var ticks = 0
    var changed = 0
    var full = 0
    val streams = mutableSetOf<Int>()
    fun encode(): String {
        val options = choices.sorted().joinToString(",").ifEmpty { "." }
        return "$ticks:$changed:$full:${streams.size}:$options"
    }
}

