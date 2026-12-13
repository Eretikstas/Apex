"""Fixed-profile, disjoint synthetic series only. No dosing or clinical output."""
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
import sys

if __package__:
    from .single_review import SINGLES, PAIRS, LABELS, MODES, require
else:
    from single_review import SINGLES, PAIRS, LABELS, MODES, require

OPTIONS = SINGLES | PAIRS | {"base"}
FOCUS = ("LOWER-", "LOWER+", "HIGHER-", "HIGHER+")
GROUPS = tuple(tuple(range(i, i + 4)) for i in (0, 4, 8))


@dataclass(frozen=True)
class Block:
    ticks: int
    streams: int
    changed: int
    visible: int
    fits: frozenset


@lru_cache(None)
def expected(s, mode, side):
    if mode in ("cmd", "isf"):
        return 864
    return sum((t + j + s) % 5 != 0 and (j % 3 != 0 or t < 42)
               for t in range(12, 84) for j in range(side * 12, side * 12 + 12))


def block(value, count):
    n, support, changed, visible, names = value.split(":")
    choices = [] if names == "." else names.split(",")
    require(choices == sorted(set(choices)) and set(choices) <= OPTIONS, "bad candidates")
    b = Block(int(n), int(support), int(changed), int(visible), frozenset(choices))
    require(b.ticks == count and 0 <= b.changed <= count and 0 <= b.streams <= 12, value)
    require(b.streams <= b.visible <= min(count, 72 * b.streams), value)
    return b


def parse(text, series=range(12)):
    data = {}
    for line in text.splitlines():
        raw, mode, name, left, right = line.split()
        s = int(raw)
        key = s, mode, name
        require(s in series and mode in MODES and name in LABELS and key not in data, line)
        data[key] = tuple(block(x, expected(s, mode, i)) for i, x in enumerate((left, right)))
    require(len(data) == len(series) * len(MODES) * len(LABELS), "incomplete grid")
    for s in series:
        for name in LABELS:
            for strong, weak in (("isf", "cmd"), ("both", "gap"), ("isf", "both"), ("cmd", "gap")):
                for a, b in zip(data[s, strong, name], data[s, weak, name]):
                    require(a.fits <= b.fits, "inconsistent candidate sets")
                    for field in ("streams", "changed", "visible"):
                        x, y = getattr(a, field), getattr(b, field)
                        require(x == y if a.ticks == b.ticks else x >= y, "inconsistent measurements")
            for m in MODES:
                for b in data[s, m, name]:
                    base_matches = b.visible == 0 and (m in ("cmd", "gap") or b.changed == 0)
                    require(("base" in b.fits) == base_matches, "inconsistent baseline")
    return data


def identify(records, *, local=True):
    # The caller supplies one fixed synthetic profile and four disjoint batches.
    # No truth label or ordering by outcome enters the inference.
    # Two additional predeclared groups are scored only by the LOWER study.
    if tuple(sorted(records)) not in GROUPS + ((12, 13, 14, 15), (16, 17, 18, 19)):
        return "hold", "incomplete"
    sides = [set(OPTIONS), set(OPTIONS)]
    support = [0, 0]
    for pair in records.values():
        if len(pair) != 2 or "base" in (pair[0].fits & pair[1].fits):
            return "hold", "unchanged-batch"
        for i, b in enumerate(pair):
            sides[i].intersection_update(b.fits)
            support[i] += b.streams
    if min(support) < 3:
        return "hold", "weak"
    if not sides[0] or not sides[1]:
        return "hold", "incompatible"
    if sides[0] != sides[1] or len(sides[0]) != 1:
        return "hold", "ambiguous"
    label = next(iter(sides[0]))
    if label not in SINGLES:
        return "hold", "pair"
    if local and any((a.fits & b.fits) != {label} for a, b in records.values()):
        return "hold", "local-ambiguity"
    return label, "single"


def decide(data, group, mode, name, revert=None):
    return identify({s: data[s, mode, "base" if s == revert else name] for s in group})


def transient(data, group, mode):
    # A second parameter appears in just one batch. The weaker comparator
    # permits a locally ambiguous batch and is never used for identification.
    counts = Counter()
    for pair in sorted(PAIRS):
        for permanent in pair.split("/"):
            for changed in group:
                records = {s: data[s, mode, pair if s == changed else permanent] for s in group}
                counts["total"] += 1
                for local in (False, True):
                    if identify(records, local=local)[0] != "hold":
                        counts["strict" if local else "pooled"] += 1
    return counts


def audit(data, group, mode):
    counts = Counter()
    for name in LABELS:
        answer, reason = decide(data, group, mode, name)
        if name in SINGLES:
            counts["hit" if answer == name else reason if answer == "hold" else "wrong"] += 1
            for s in group:
                if decide(data, group, mode, name, s)[0] != "hold":
                    counts["false_revert"] += 1
        elif answer != "hold":
            counts["false_control"] += 1
    return counts


if __name__ == "__main__":
    rows = parse("".join(Path(x).read_text() for x in sys.argv[1:]))
    for g in GROUPS:
        for m in MODES:
            print(g[0], m, dict(audit(rows, g, m)), dict(transient(rows, g, m)), *[decide(rows, g, m, k)[1] for k in FOCUS])
        for name in FOCUS:
            blocks = [rows[s, "both", name] for s in g]
            print(name, *[sum(getattr(b, key) for pair in blocks for b in pair)
                           for key in ("ticks", "changed", "visible")],
                  *[sum(pair[i].streams for pair in blocks) for i in (0, 1)])
