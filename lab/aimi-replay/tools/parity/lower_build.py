"""Generate an instrumented offline copy. No changes to either source tree."""
from pathlib import Path
import sys
import build


def once(text, key, replacement):
    if text.count(key) != 1:
        raise ValueError(key)
    return text.replace(key, replacement)


def generate(root):
    src = "\n".join(build.generate(root, single_log=True))
    engine = build.pinned(root, build.APP)["DetermineBasalAutoISF"]
    a = src.index("class AppEngine(")
    b = src.index("class Experiment {")
    body = src[a:b]
    # Label exits in the application copy by their original source line.
    original = engine.splitlines()
    start = original.index("class DetermineBasalAutoISF(")
    lines = body.splitlines(keepends=True)
    for i, line in enumerate(original, 1):
        if i >= 960 and line.strip().startswith(("return setTempBasal(", "return rT")):
            j = i - 1 - start
            if lines[j].rstrip() != line.rstrip():
                raise ValueError(f"source offset {i}")
            lines[j] = f"            exitLine = {i}\n" + lines[j]
    body = "".join(lines)
    body = once(body, "    fun setTempBasal(", """    var exitLine = 0
    var roundedMinutes: Int? = null
    var rawMinutes: Double? = null
    var rawRate: Double? = null
    var request: Double? = null
    fun setTempBasal(""")
    body = once(body, "        var rate = _rate", "        request = _rate\n        var rate = _rate")
    body = body.replace("            var rate = basal + (2 * insulinReq)\n            rate = round_basal(rate)",
                "            var rate = basal + (2 * insulinReq)\n            rawRate = rate\n            rate = round_basal(rate)")
    key = "var durationReq = round(60 * worstCaseInsulinReq / profile.current_basal)"
    if body.count(key) != 3:
        raise ValueError(key)
    body = body.replace(key, "rawMinutes = 60 * worstCaseInsulinReq / profile.current_basal\n                " + key)
    bucket = "durationReq = round(durationReq / 30.0) * 30"
    if body.count(bucket) != 3:
        raise ValueError(bucket)
    body = body.replace(bucket, bucket + "\n                roundedMinutes = durationReq")
    src = src[:a] + body + src[b:]
    src = once(src, "private val autoIsfFactors = Factors()", "val autoIsfFactors = Factors()\n    var beforeLimits = 1.0")
    src = once(src, "var liftISFlimited: Double = liftISF", "beforeLimits = liftISF\n        var liftISFlimited: Double = liftISF")
    yield src[:src.index("private class Fit(")]
    yield build.part(src, "private fun trace(", "private fun singleLog(")
    yield build.part(src, "private fun singleLog(", "    val variants =")
    yield build.part(src, "    val target = 100.0\n    fun context(", "            val model =")
    yield (build.HERE / "lower.kt").read_text()
    yield "}\nfun main() = Experiment().run()"


if __name__ == "__main__":
    print("\n".join(generate(Path(sys.argv[1]))))
