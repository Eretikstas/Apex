"""Joint LOWER/PP replay. One replication and one new waveform family."""
from pathlib import Path
import sys
import build
import lower_validation
from lower_build import once


def generate(root):
    src = lower_validation.generate(root)
    head = src[:src.index("            val block = samplesByHalf")]
    head = once(head, "val p = stream * 0.81", "val p = (if (stress) 1.13 else 0.0) + stream * 0.81")
    head = once(head, "return level + (18 + stream % 5)", """val perturb = if (!stress || i < 180) 0.0 else when (stream % 4) {
        0 -> 36.0 * sin(Math.PI * (i - 180).coerceAtMost(120) / 120.0).pow(2)
        1 -> -19.0 * sin(Math.PI * (i - 180).coerceAtMost(90) / 90.0).pow(2)
        2 -> if (i < 205) -16.0 else 0.0
        else -> 0.0
    }
    return level + perturb + (18 + stream % 5)""")
    head = once(head, "val samplesByHalf = Array(2) { Support(rivals.keys) }",
                "val tests = linkedMapOf<String, Array<Fit>>()")
    yield head
    yield build.part(src, "            val cache = mutableMapOf<String, Double>()", "            block.ticks++")
    yield (build.HERE / "dual.kt").read_text()
    yield src[src.index("private var cadence = 5"):]


if __name__ == "__main__":
    print("\n".join(generate(Path(sys.argv[1]))))
