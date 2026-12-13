// Alternate collector for the single-log fixture. Report candidate sets, never choose
// a label in the generator. Each block contains 12 independent synthetic streams.
private class Fit(private val useIsf: Boolean) {
    private val blocks = Array(2) { Block() }

    private class Block {
        val streams = mutableSetOf<Int>()
        var options: Set<String>? = null
        var used = 0
        var changed = 0
        var visible = 0
        fun encode(): String {
            val names = checkNotNull(options).sorted().joinToString(",").ifEmpty { "." }
            return "$used:${streams.size}:$changed:$visible:$names"
        }
    }

    fun add(stream: Int, sample: Observation, predicted: Map<String, Observation>) {
        val b = blocks[stream / 12]
        b.used++
        val base = predicted.getValue("base")
        if (abs(sample.isf - base.isf) > 1e-8) b.changed++
        if (sample.cmd.effectFrom(base.cmd) != 0) {
            b.streams.add(stream)
            b.visible++
        }
        b.options = (b.options ?: predicted.keys).filterTo(mutableSetOf()) { k ->
            val p = predicted.getValue(k)
            if (useIsf) sample.matches(p) else sample.cmd.effectFrom(p.cmd) == 0
        }
    }

    fun result() = blocks.joinToString(" ") { it.encode() }
}

fun run() {
    // First cohort reproduces the earlier four series. Later cohorts have
    // different periods and phases. No response-dependent sampling.
    for (s in 0..11) rangeLog(s)
}
