"""One fixed extension per group. Matched synthetic frequency stress, no actuation."""
from pathlib import Path
import sys
import cadence_build
import build
from lower_build import once


def generate(root):
    src = "\n".join(cadence_build.generate(root))
    head = src[:src.index("            val model = mutableMapOf<Double, Result>()")]
    head = once(head, "val p = stream * 0.81 + s * 1.65",
                "val p = stream * 0.81 + s * 1.65 + 2.37 + 0.37 * sin(stream * 2.63 + s)")
    # A fresh phase shift for both arms. Slow only the two primary waves in the stress arm.
    head = once(head, "t * (0.046 + s * 0.006)", "speed * t * (0.046 + s * 0.006)")
    head = once(head, "t * (0.011 + s * 0.002)", "speed * t * (0.011 + s * 0.002)")
    head = once(head, "val tests = linkedMapOf<String, Array<Fit>>()", "val samplesByHalf = Array(2) { Support(rivals.keys) }")
    yield head
    yield (build.HERE / "lower_followup.kt").read_text()
    yield build.part(src, "private var cadence = 5", "private class Fit(")
    yield "}\nfun main() = Experiment().run()"


if __name__ == "__main__":
    print("\n".join(generate(Path(sys.argv[1]))))
