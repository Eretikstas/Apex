            val actual = labels.associateWith { name ->
                Reference(rivals.getValue(name)).evaluate(app, 100.0, target)
            }
            fun observe(name: String, x: Double, truth: String?) {
                check(x.isFinite() && x > 0)
                val response = if (abs(x - ref) <= 1e-8) false else {
                    val a = projected(ref)
                    val b = projected(x)
                    a.cmd.effectFrom(b.cmd) != 0 || a.duration != b.duration || a.rate != b.rate
                }
                for (mode in if (stress) listOf("all", "cut") else listOf("repeat")) {
                    if (mode == "cut" && i >= 180 && stream % 4 != 3) continue
                    val key = "$mode $name"
                    val fit = tests.getOrPut(key) { Array(2) { Fit(rivals.keys.toMutableSet()) } }[stream / 12]
                    fit.used++
                    if (abs(x - ref) > 1e-8) fit.changed++
                    if (response) {
                        fit.full++
                        fit.streams.add(stream)
                        if (i < 180 || stream % 4 == 3) fit.clean.add(stream)
                    }
                    fit.options.removeAll { k ->
                        val y = cache.getOrPut(k) { predict(rivals.getValue(k)) }
                        check(y.isFinite() && y > 0)
                        abs(y - x) > 1e-8
                    }
                    if (truth != null) check(truth in fit.options)
                }
            }
            observe("base", ref, "base")
            for ((k, x) in actual) observe(k, x, k)
            // Negative controls: a second weight for only one window or an off-grid shift.
            val inWindow = i in 180..209
            observe("drift", if (inWindow) ref * 1.07 else ref, null)
            for (p in pp) for (l in lower) {
                val pair = actual.getValue("$p/$l")
                for ((first, second) in listOf(p to l, l to p)) {
                    val single = actual.getValue(first)
                    observe("pulse:$first:$second", if (inWindow) pair else single, null)
                    observe("rare:$first:$second", if (inWindow && stream == 0) pair else single, null)
                }
            }
        }
    }
    for ((key, pair) in tests) println("$cadence $s $key ${pair[0].encode()} ${pair[1].encode()}")
}
private val pp = listOf("PP-", "PP+")
private val lower = listOf("LOWER-", "LOWER+")
private val labels = pp + lower + pp.flatMap { p -> lower.map { l -> "$p/$l" } }
private var stress = false
private val speed = 0.0
private class Fit(val options: MutableSet<String>) {
    var used = 0
    var changed = 0
    var full = 0
    val streams = mutableSetOf<Int>()
    val clean = mutableSetOf<Int>()
    fun encode(): String {
        val names = options.sorted().joinToString(",").ifEmpty { "." }
        return "$used:$changed:$full:${streams.size}:${clean.size}:$names"
    }
}

fun run() {
    for (m in listOf(3, 5, 4, 2, 1)) {
        cadence = m
        for (f in listOf(false, true)) {
            stress = f
            for (s in 12..19) singleLog(s)
        }
    }
}
