"""Isolated cadence sensitivity study. Leave APS delta units and SMB gate alone."""
import sys
from pathlib import Path
from lower_build import generate, once


def three(root):
    src = "\n".join(generate(root))
    # Keep a 360-minute observation period [60,420), with a distinct warmup.
    for old, new in (
        ("val history = (0..415).map", "val history = (0..417).map"),
        ("for (i in 5..415 step 5)", "for (i in 6..417 step 3)"),
        ("val minutesAtRate = duration.coerceIn(0, 5)", "val minutesAtRate = duration.coerceIn(0, 3)"),
        ("basal * (5 - minutesAtRate)", "basal * (3 - minutesAtRate)"),
    ):
        src = once(src, old, new)
    # i / 5 in the missing-record mask denotes wall-clock slots, not loop indices.
    return src


if __name__ == "__main__":
    print(three(Path(sys.argv[1])))
