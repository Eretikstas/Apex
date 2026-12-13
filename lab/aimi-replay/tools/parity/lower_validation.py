"""Fresh waveforms, including a mixture fixed before the validation run."""
import sys
from pathlib import Path
import lower_followup
from lower_build import once


def generate(root):
    src = "\n".join(lower_followup.generate(root))
    # Do not reuse the development shifts. Keep the two matched modes and add
    # a third, with cadence-independent stream frequencies from 0.4 to 1.2.
    src = once(src, "2.37 + 0.37 * sin(stream * 2.63 + s)",
               """4.51 + 0.81 * cos(3.1 * stream - 0.41 * s)
    val ratio = if (speed == 0.0) 0.4 + ((stream * 7 + s * 3) % 17) / 20.0 else speed""")
    if src.count("speed * t *") != 2:
        raise ValueError("unexpected harmonics")
    src = src.replace("speed * t *", "ratio * t *")
    src = once(src, "val level = 100 + (stream % 6) * 17",
               "val level = 100 + (stream % 6) * 17 + 3.0 * sin(t * 0.017 + stream)")
    return once(src, "listOf(1.0, 0.5)", "listOf(1.0, 0.5, 0.0)")


if __name__ == "__main__":
    print(generate(Path(sys.argv[1])))
