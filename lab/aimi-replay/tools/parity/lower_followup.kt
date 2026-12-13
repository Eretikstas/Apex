            val block = samplesByHalf[stream / 12]
            val possible = block.possible
            val cache = mutableMapOf<String, Double>()
            val outputs = mutableMapOf<Double, Result>()
            fun projected(x: Double): Result = outputs.getOrPut(x) {
                val out = appTick(appEngine, tick, meta, now, chain, observedStatus, true, x)
                val result = Result(x, probeDecision(out, chain.temp, 0.5), out.duration, out.rate)
                val copy = testTick(testEngine, tick, meta, now, chain, gs, true, x)
                check(result.same(Result(x, probeDecision(copy, chain.temp, 0.5), copy.duration, copy.rate)))
                result
            }
            val ref = Reference(baseline).evaluate(app, 100.0, target)
            check(ref.isFinite() && ref > 0 && abs(predict(baseline) - ref) <= 1e-8)
            block.ticks++
            for (name in lowerNames) {
                val x = Reference(variants.getValue(name)).evaluate(app, 100.0, target)
                check(x.isFinite() && x > 0)
                val fit = possible.getValue(name)
                fit.removeAll { k ->
                    val y = cache.getOrPut(k) { predict(rivals.getValue(k)) }
                    check(y.isFinite() && y > 0)
                    abs(y - x) > 1e-8
                }
                check(name in fit)
                if (abs(x - ref) <= 1e-8) continue // Same engine inputs, hence no command support.
                val stats = block.details.getValue(name)
                stats.changed++
                stats.isfStreams.add(stream)
                val before = projected(ref)
                val after = projected(x)
                val short = before.cmd.effectFrom(after.cmd) != 0
                if (short) stats.short++
                if (short || before.duration != after.duration || before.rate != after.rate) {
                    stats.full++
                    stats.streams.add(stream)
                }
            }
        }
    }
    for ((half, block) in samplesByHalf.withIndex()) for (name in lowerNames) {
        val x = block.details.getValue(name)
        val options = block.possible.getValue(name).sorted().joinToString(",")
        println("$cadence $speed $s $half $name ${block.ticks} ${x.changed} ${x.isfStreams.size} ${x.short} ${x.full} ${x.streams.size} $options")
    }
}

private val lowerNames = listOf("LOWER-", "LOWER+")
private var speed = 1.0
private class Detail {
    var changed = 0
    var full = 0
    var short = 0
    val isfStreams = mutableSetOf<Int>()
    val streams = mutableSetOf<Int>()
}
private inner class Support(keys: Set<String>) {
    var ticks = 0
    val details = lowerNames.associateWith { Detail() }
    val possible = lowerNames.associateWith { keys.toMutableSet() }
}

fun run() {
    for (m in listOf(3, 5, 4, 2, 1)) {
        cadence = m
        for (f in listOf(1.0, 0.5)) {
            speed = f
            for (s in 12..19) singleLog(s)
        }
    }
}
