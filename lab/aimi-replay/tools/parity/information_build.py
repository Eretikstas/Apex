"""Fixed-budget synthetic design comparison; never an instruction to change BG."""
import sys
from pathlib import Path
import build
from current_build import generate
from lower_build import once


def source(root):
    src = generate(root)
    src = once(src, "private var cadence = 5", "private var design = 0\nprivate var cadence = 5")
    src = once(src, "val p = stream * 0.81 + s * 1.65", """val p = stream * 0.81 + s * 1.65 + when (design) {
        0 -> 0.0
        1, 2 -> 2.37
        else -> 4.93 + 0.43 * cos(0.7 * stream + s)
    }""")
    src = once(src, "val level = 100 + (stream % 6) * 17\n    return level",
               """val level = if (design == 2 || design == 4) 98 + (stream % 6) * 4 else 100 + (stream % 6) * 17
    return level""")
    src = once(src, "for (s in 12..19) singleLog(s)", """for (d in 0..4) {
            design = d
            for (s in 12..19) singleLog(s)
        }""")
    # Retain exact ISF compatibility against all 129 rivals. Commands here only
    # measure support, never remove an otherwise plausible alternative.
    a = src.index("            val model = mutableMapOf<Double, Result>()")
    b = src.index("private var design", a)
    return src[:a] + (build.HERE / "information.kt").read_text() + src[b:src.index("private class Fit(", b)] + src[src.index("fun run(args: Array<String>)", b):]


if __name__ == "__main__":
    print(source(Path(sys.argv[1])))
