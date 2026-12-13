"""Audit one-log synthetic results, separating missed changes from incorrect labels."""
from collections import Counter
from functools import lru_cache
from pathlib import Path
import sys

if __package__:
    from .review import SINGLES, PAIRS, CONTEXTS, require
else:
    from review import SINGLES, PAIRS, CONTEXTS, require

MODES = ("cmd", "gap", "isf", "both")
MIXED = {f"{tag}:{k}" for tag in ("hidden", "switch") for k in SINGLES}
LABELS = SINGLES | PAIRS | CONTEXTS | MIXED


@lru_cache(None)
def count_ticks(s, mode):
    if mode in ("cmd", "isf"):
        return 1728
    return sum((t + j + s) % 5 != 0 and (j % 3 != 0 or t < 42)
               for t in range(12, 84) for j in range(24))


def parse(text):
    rows = {}
    for line in text.splitlines():
        series, mode, label, n, first, second, size, answer, reason = line.split()
        s, n, a, b, size = map(int, (series, n, first, second, size))
        key = s, mode, label
        require(key not in rows and mode in MODES and label in LABELS and s in range(4), line)
        require(n == count_ticks(s, mode) and 0 <= a <= 12 and 0 <= b <= 12 and 0 <= size <= 129, line)
        if size == 0:
            allowed = {"incompatible"}
        elif min(a, b) < 3:
            allowed = {"weak"}
        elif size > 1:
            allowed = {"ambiguous"}
        else:
            allowed = {"pair", "single"}
        require(reason in allowed and (answer in SINGLES if reason == "single" else answer == "hold"), line)
        rows[key] = (a, b, size, answer, reason)
    require(len(rows) == 4 * len(MODES) * len(LABELS), "incomplete grid")
    for s in range(4):
        for label in LABELS:
            for strong, weak in (("isf", "cmd"), ("both", "gap"), ("cmd", "gap"), ("isf", "both")):
                x, y = rows[s, strong, label], rows[s, weak, label]
                require(x[2] <= y[2], "lost hypotheses with less evidence")
                require(all(x[i] >= y[i] for i in (0, 1)), "increased support with less data")
                if strong in ("isf", "both") and weak in ("cmd", "gap"):
                    require(x[:2] == y[:2], "ISF cannot provide command support")
    return rows


def summary(rows, mode, series=range(4)):
    c = Counter()
    for (s, m, k), (_, _, _, answer, reason) in rows.items():
        if m != mode or s not in series:
            continue
        if k in SINGLES:
            c["correct" if answer == k else reason if answer == "hold" else "wrong"] += 1
        elif answer != "hold":
            c["false_pair" if k in PAIRS else "false_context" if k in CONTEXTS else k.split(":")[0]] += 1
    return c


if __name__ == "__main__":
    data = parse(Path(sys.argv[1]).read_text())
    for m in MODES:
        for i in range(4):
            print(i, m, count_ticks(i, m), dict(summary(data, m, [i])))
        print(m, dict(summary(data, m)))
