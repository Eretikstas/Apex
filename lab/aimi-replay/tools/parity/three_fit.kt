            if ((i / 5 + stream + s) % 5 == 0 || (stream % 3 == 0 && i >= 210)) continue
            val side = stream / 12
            val cache = mutableMapOf<String, Double>()
            val names = listOf("base", "LOWER-", "LOWER+")
            for (name in names) {
                val sample = Reference(candidates.getValue(name)).evaluate(app, 100.0, target)
                val group = "$s $name $side"
                val possible = options.getOrPut(group) { candidates.keys.toMutableSet() }
                possible.removeAll { k ->
                    val predicted = cache.getOrPut(k) {
                        windowSens(readings, times, now, tick, weights = candidates.getValue(k), appSignal = gs)
                    }
                    check(predicted.isFinite() && sample.isFinite())
                    abs(predicted - sample) > 1e-8
                }
                check(name in possible)
                used[group] = (used[group] ?: 0) + 1
            }
        }
    }
}

private val options = linkedMapOf<String, MutableSet<String>>()
private val used = mutableMapOf<String, Int>()
private val candidates = buildMap<String, AisfWeights> {
    val base = AisfWeights(min = 0.65)
    put("base", base)
    for ((k, a) in arms) {
        val x = shift(base, a)
        put(k, x)
        for ((j, b) in arms) {
            if (a.setting.ordinal < b.setting.ordinal) put("$k/$j", shift(x, b))
        }
    }
}

fun run() {
    check(candidates.size == 129)
    for (s in 0..19) singleLog(s)
    for ((group, labels) in options) {
        println("$group ${used.getValue(group)} ${labels.sorted().joinToString(",")}")
    }
}
