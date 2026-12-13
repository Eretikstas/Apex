            fun observe(key: String, bg: Double) {
                val pair = tests.getOrPut(key) { Array(2) { Probe() } }
                pair[stream/12].add(stream, app.glucose, target, bg, baseline.lower)
            }
            // Read the factor from the actual formula without using the scenario
            // as an input to Probe. Decimal rounding is a stress assumption.
            for ((k,w) in rivals) {
                val ref = Reference(w)
                ref.evaluate(app,target,target)
                val bg = ref.autoIsfFactors.bgIsf
                observe(k,bg)
                if (k == "base" || k == "LOWER+" || k == "LOWER-") {
                    for (shift in listOf(-5.0,5.0)) {
                        val stale = Reference(w)
                        stale.evaluate(app,target,target+shift)
                        observe("target$shift:$k",stale.autoIsfFactors.bgIsf)
                    }
                    observe("offset:$k",bg+0.003)
                }
            }
        }
    }
    for ((k,pair) in tests) println("$cadence $s $k ${pair[0].encode()} ${pair[1].encode()}")
}

// Only check the LOWER channel. No assertion about a second setting,
// final sensitivity, command effect, or the cause of an excursion.
private class Probe {
    var used = 0
    var informative = 0
    var fits = 7
    val streams = mutableSetOf<Int>()
    fun add(j: Int, glucose: Double, target: Double, bg: Double, original: Double) {
        check(glucose.isFinite() && bg.isFinite())
        used++
        val distance = target + 10.0 - glucose
        if (distance <= 0.0) return
        val slope = when {
            distance <= 10.0 -> -0.02*distance
            distance <= 40.0 -> -0.2-0.01*(distance-10.0)
            else -> -0.5
        }
        val rounded = round(bg * 1000.0)/1000.0
        var here = 0
        for (i in 0..2) {
            val value = original + (i-1)*WeightProbe.LOWER.step
            if (abs(1.0+slope*value-rounded) <= 0.0005000001) here = here or (1 shl i)
        }
        fits = fits and here
        if (here == 1 || here == 2 || here == 4) {
            streams.add(j)
            informative++
        }
    }
    fun encode() = "$used:$informative:${streams.size}:$fits"
}
fun run() {
    for (m in listOf(3,5,4,2,1)) {
        cadence = m
        for (s in 12..19) singleLog(s)
    }
}
}
fun main() = Marker().run()
