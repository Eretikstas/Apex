            fun inspect(w: AisfWeights): Step {
                val r = Reference(w)
                val x = r.evaluate(app, 100.0, target)
                appEngine.exitLine = 0
                appEngine.roundedMinutes = null
                appEngine.rawMinutes = null
                appEngine.rawRate = null
                appEngine.request = null
                val out = appTick(appEngine, tick, meta, now, chain, observedStatus, true, x)
                val y = windowSens(readings, times, now, tick, weights = w, appSignal = gs)
                val other = testTick(testEngine, tick, meta, now, chain, gs, true, y)
                val a = Observation(x, probeDecision(out, chain.temp, 0.5))
                val b = Observation(y, probeDecision(other, chain.temp, 0.5))
                check(a.matches(b) && out.duration == other.duration && out.rate == other.rate && out.units == other.units)
                return Step(r.autoIsfFactors.bgIsf, r.beforeLimits, r.autoIsfFactors.finalIsf, a,
                    out.duration, out.rate, appEngine.exitLine, appEngine.roundedMinutes, appEngine.rawMinutes, appEngine.rawRate, appEngine.request)
            }
            val base = inspect(baseline)
            val lost = (i / 5 + stream + s) % 5 == 0 || (stream % 3 == 0 && i >= 210)
            for (name in listOf("LOWER-", "LOWER+")) {
                val alt = inspect(shift(baseline, arms.getValue(name)))
                val key = "$s $name ${stream / 12} " + if (lost) "lost" else "kept"
                val stats = counts.getOrPut(key) { sortedMapOf() }
                fun mark(tag: String) { stats[tag] = (stats[tag] ?: 0) + 1 }
                mark("ticks")
                val projected = base.obs.cmd.effectFrom(alt.obs.cmd) != 0
                val duration = base.duration != alt.duration
                val full = projected || duration || base.rate != alt.rate
                if (projected) seen.getOrPut(key) { mutableSetOf() }.add(stream)
                if (full) seenFull.getOrPut(key) { mutableSetOf() }.add(stream)
                if (abs(base.obs.isf - alt.obs.isf) > 1e-8) {
                    mark("isf")
                    mark("branch${base.exit}_${alt.exit}")
                } else check(!full)
                mark(when {
                    base.bg == alt.bg -> "sameFactor"
                    base.lift == alt.lift -> "combined"
                    base.finalFactor == alt.finalFactor -> "limits"
                    abs(base.obs.isf - alt.obs.isf) <= 1e-8 -> "isfRound"
                    projected -> "projected"
                    duration -> "durationOnly"
                    full -> "rateOnly"
                    base.exit != alt.exit -> "differentPath"
                    base.minutes != alt.minutes && base.rounded != null && alt.rounded != null ->
                        if (base.rounded == alt.rounded) "durationRound" else "durationLimit"
                    base.minutes != alt.minutes -> "durationConverged"
                    base.request != alt.request -> "rateConverged"
                    base.rawRate != alt.rawRate -> "rateRound"
                    else -> "sameRequest"
                })
            }
        }
    }
}

private data class Step(val bg: Double, val lift: Double, val finalFactor: Double, val obs: Observation,
    val duration: Int?, val rate: Double?, val exit: Int, val rounded: Int?, val minutes: Double?, val rawRate: Double?, val request: Double?)
private val counts = linkedMapOf<String, MutableMap<String, Int>>()
private val seen = mutableMapOf<String, MutableSet<Int>>()
private val seenFull = mutableMapOf<String, MutableSet<Int>>()
fun run() {
    for (s in 0..19) {
        singleLog(s)
        for ((key, stats) in counts) {
            val a = seen[key]?.size ?: 0
            val b = seenFull[key]?.size ?: 0
            println("$key $a $b " + stats.entries.joinToString(" ") { "${it.key}=${it.value}" })
        }
        counts.clear()
    }
}
