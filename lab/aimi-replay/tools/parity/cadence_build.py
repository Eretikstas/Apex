"""Generate an offline matched-time grid. Only synthetic inputs."""
from pathlib import Path
import sys
import build
from lower_build import once


def generate(root):
    src = "\n".join(build.generate(root, single_log=True))
    prefix = src[:src.index("private class Fit(")]
    for key, value in [
        ("val minutesAtRate = duration.coerceIn(0, 5)", "val minutesAtRate = duration.coerceIn(0, cadence)"),
        ("basal * (5 - minutesAtRate)", "basal * (cadence - minutesAtRate)"),
    ]:
        prefix = once(prefix, key, value)
    # Share only the weight-independent curve fit within one tick.
    a = prefix.index("    private fun windowSens(")
    b = prefix.index("    private fun runTickAutoIsf(", a)
    fn = prefix[a:b]
    fn = once(fn, "appSignal: GlucoseStatusAIMI? = null): Double {",
              "appSignal: GlucoseStatusAIMI? = null): (AisfWeights) -> Double {")
    fn = once(fn, "if (i0 < 4) return sens", "check(i0 >= 4)")
    fn = once(fn, "var acceWeight = 1.0", "return fun(weights: AisfWeights): Double {\n        var acceWeight = 1.0")
    fn = once(fn, "return rounded(sens / limit(lift))\n    }", "return rounded(sens / limit(lift))\n        }\n    }")
    prefix = prefix[:a] + fn + prefix[b:]
    # Omit diagnostic strings in the disposable reference evaluator.
    start = prefix.index("private class Reference(")
    tail = prefix[start:]
    tail = "\n".join(line for line in tail.splitlines() if not line.strip().startswith("consoleError.add("))
    yield prefix[:start] + tail
    trial = build.part(src, "private fun trace(", "            val model =")
    for key, value in [
        ('val tests = listOf("cmd", "gap", "isf", "both").associateWith { mutableMapOf<String, Fit>() }',
         'val tests = linkedMapOf<String, Array<Fit>>()'),
        ("val history = (0..415).map", "val history = (0..419).map"),
        ("for (i in 5..415 step 5)", "for (i in ((5 + cadence - 1) / cadence * cadence)..419 step cadence)"),
        ("if (i < 60) continue", """if (i < 60) continue
            if ((i / 5 + stream + s) % 5 == 0 || (stream % 3 == 0 && i >= 210)) continue"""),
    ]:
        trial = once(trial, key, value)
    yield trial
    yield (build.HERE / "cadence.kt").read_text()
    yield "}\nfun main(args: Array<String>) = Experiment().run(args)"


if __name__ == "__main__":
    print("\n".join(generate(Path(sys.argv[1]))))
