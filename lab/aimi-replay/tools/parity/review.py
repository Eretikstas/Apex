"""Audit a complete synthetic parity run, including all withheld and incorrect answers."""
from collections import Counter
from itertools import combinations, product
from pathlib import Path
import sys

WEIGHTS = "ACCE BRAKE PP DURA LOWER HIGHER MIN MAX".split()
SINGLES = {w + d for w in WEIGHTS for d in "-+"}
PAIRS = {a + x + "/" + b + y for a, b in combinations(WEIGHTS, 2) for x, y in product("-+", repeat=2)}
CONTEXTS = {"base", "basal", "carbs", "iob"}
MODES = "legacy shadow aligned isolated commands rivals strict".split()
FULL = MODES[3:]
SERIES = range(4)
TICKS = 24 * 72
REASONS = {"weak", "incompatible", "ambiguous", "pair", "single"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def parse(text):
    counters, rows = {}, {}
    fields = {m + "-" + f for m in MODES for f in ("tested", "cmd", "isf", "long")}
    fields.update({"cycles", "long", "pairs-tested", "pairs-different"})
    for line in text.splitlines():
        kind, series, *rest = line.split()
        s = int(series)
        require(s in SERIES, line)
        if kind == "series":
            require(s not in counters, line)
            c = Counter()
            for item in rest:
                key, value = item.split("=")
                require(key in fields and key not in c and int(value) > 0, line)
                c[key] = int(value)
            require(c["cycles"] == TICKS and c["long"] <= TICKS, line)
            require(c["pairs-tested"] == len(PAIRS) * TICKS, line)
            require(c["pairs-different"] <= c["pairs-tested"], line)
            for m in MODES:
                count = c[m + "-tested"]
                require(count == (1 + len(SINGLES)) * TICKS, line)
                require(c[m + "-cmd"] <= count and c[m + "-long"] <= c[m + "-isf"] <= count, line)
                require(c[m + "-long"] <= c["long"] * 17, line)
            counters[s] = c
            continue
        require(kind == "arm", line)
        mode, label, v, hit, miss, n, verdict, reason = rest
        visible, hit, miss, streams = map(int, (v, hit, miss, n))
        key = s, mode, label
        require(key not in rows and mode in MODES and s in counters, line)
        require(0 <= streams <= 24 and streams <= visible <= 72 * streams, line)
        require(min(hit, miss) >= 0 and hit + miss <= visible, line)
        require(reason in REASONS and (reason == "weak") == (streams < 3), line)
        require(verdict in SINGLES if reason == "single" else verdict == "hold", line)
        require(label != "base" or visible == 0, line)
        require(reason != "pair" or mode in ("strict", "rivals"), line)
        rows[key] = (visible, hit, miss, streams, verdict, reason)
    expected = {(s, m, k) for s in SERIES for m in MODES
                for k in SINGLES | CONTEXTS | (PAIRS if m in FULL else set())}
    require(rows.keys() == expected, "Missing or unexpected series, scenario or mode")
    for (s, mode, label), r in rows.items():
        ref = rows[s, "strict", label]
        require((r[0], r[3]) == (ref[0], ref[3]), "Inconsistent measured response")
    return counters, rows


def summary(rows, mode, series=SERIES):
    counts = Counter()
    for (s, m, k), (_, _, _, _, decision, reason) in rows.items():
        if m != mode or s not in series:
            continue
        if k in SINGLES:
            counts["held" if decision == "hold" else "correct" if k == decision else "wrong"] += 1
            counts[reason] += 1
        elif decision != "hold":
            counts["false_pair" if k in PAIRS else "false_context"] += 1
    return counts


def report(counters, rows):
    c = sum(counters.values(), Counter())
    print("ticks", c["cycles"], "pairs tested", c["pairs-tested"], "different", c["pairs-different"])
    print("mode tested isf_diff cmd_diff correct wrong held false_pair false_context")
    for mode in MODES:
        t = summary(rows, mode)
        print(mode, c[mode+"-tested"], c[mode+"-isf"], c[mode+"-cmd"], t["correct"], t["wrong"],
              t["held"], t["false_pair"] if mode in FULL else "-", t["false_context"])
    for s in SERIES:
        print("strict", s, dict(summary(rows, "strict", [s])))
    for w in WEIGHTS:
        print(w, *(sum(rows[s, "strict", w + d][4] == w + d for s in SERIES) for d in "-+"))


if __name__ == "__main__":
    report(*parse(Path(sys.argv[1]).read_text()))
