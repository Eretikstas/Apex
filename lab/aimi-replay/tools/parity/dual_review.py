"""LOWER/PP synthetic attribution audit. No therapeutic output."""
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
import sys
if __package__:
    from . import cadence_review as audit
else:
    import cadence_review as audit

require = audit.require
STEPS = audit.STEPS
GROUPS = audit.GROUPS
MODES = ("repeat", "all", "cut")
PP = ("PP-", "PP+")
LOWER = ("LOWER-", "LOWER+")
SINGLE = LOWER + PP
PAIRS = {f"{p}/{l}" for p in PP for l in LOWER}
PULSES = {f"{tag}:{a}:{b}" for tag in ("pulse", "rare") for p in PP for l in LOWER
          for a, b in ((p, l), (l, p))}
CASES = PAIRS | PULSES | set(SINGLE) | {"base", "drift"}


@dataclass(frozen=True)
class Block:
    ticks: int
    changed: int
    visible: int
    streams: int
    clean: int
    fits: frozenset


@lru_cache(None)
def expected(m, s, side, mode):
    return sum((t // 5 + j + s) % 5 != 0 and (j % 3 != 0 or t < 210)
               and (mode != "cut" or t < 180 or j % 4 == 3)
               for t in range(60, 420, m) for j in range(side * 12, side * 12 + 12))


def parse(text, steps=STEPS):
    rows = {}
    for line in text.splitlines():
        step, series, mode, label, left, right = line.split()
        m, s = int(step), int(series)
        key = m, s, mode, label
        require(m in steps and m in STEPS and s in range(12, 20) and mode in MODES, line)
        require(key not in rows and label in CASES, line)
        pair = []
        for i, raw in enumerate((left, right)):
            *fields, opt = raw.split(":")
            names = [] if opt == "." else opt.split(",")
            b = Block(*map(int, fields), frozenset(names))
            require(names == sorted(b.fits) and b.fits <= audit.prior.OPTIONS, line)
            require(b.ticks == expected(m, s, i, mode), line)
            require(0 <= b.clean <= b.streams <= 12, line)
            require(b.streams <= b.visible <= b.changed <= b.ticks, line)
            require(b.visible <= b.streams * (360 // m), line)
            require(("base" in b.fits) == (b.changed == 0), line)
            if label in audit.prior.OPTIONS:
                require(label in b.fits, line)
            if mode == "cut":
                require(b.streams == b.clean, line)
            pair.append(b)
        rows[key] = tuple(pair)
    require(len(rows) == len(steps) * 8 * len(MODES) * len(CASES), "incomplete grid")
    for (m, s, mode, k), pair in rows.items():
        if mode == "all":
            for a, b in zip(pair, rows[m, s, "cut", k]):
                require(a.fits <= b.fits and b.streams == a.clean, "invalid exclusion")
                require(a.changed >= b.changed and a.visible >= b.visible, "unexpected response")
    return rows


def signature(rows, m, group, mode, label):
    # The scenario label only selects a fixture. The scorer sees no truth.
    records = {s: rows[m, s, mode, label] for s in group}
    return audit.prior.identify(records)


@dataclass(frozen=True)
class Epoch:
    start: int
    end: int
    revision: str


def stable(epochs):
    """External intervals must cover [0,420) including warmup, without gaps."""
    end = 0
    revision = None
    for part in epochs:
        if (type(part.start) is not int or type(part.end) is not int or
                part.start != end or not end < part.end <= 420 or
                not isinstance(part.revision, str) or not part.revision.strip()):
            return False
        if revision is not None and revision != part.revision:
            return False
        end, revision = part.end, part.revision
    return end == 420


def guarded(records, history):
    # A complete, independently supplied revision timeline per curve is required.
    # A single snapshot or an inferred label is not a timeline.
    expected_keys = {(s, j) for s in records for j in range(24)}
    if not history or set(history) != expected_keys:
        return "hold", "unknown-history"
    revisions = set()
    for parts in history.values():
        if not parts or not stable(parts):
            return "hold", "unstable-history"
        revisions.add(parts[0].revision)
    if len(revisions) != 1:
        return "hold", "mixed-history"
    return audit.prior.identify(records)


def screen(full, cut, history):
    """Report a compatible signature only if both views independently agree."""
    if full.keys() != cut.keys() or tuple(sorted(full)) not in GROUPS:
        return "hold", "incomplete"
    for s in full:
        if len(full[s]) != 2 or len(cut[s]) != 2:
            return "hold", "incomplete"
        for a, b in zip(full[s], cut[s]):
            if not (a.ticks > b.ticks > 0 and a.fits <= b.fits and b.streams == a.clean
                    and a.visible >= b.visible and a.changed >= b.changed):
                return "hold", "inconsistent-views"
    main, why = guarded(full, history)
    if main == "hold":
        return main, why
    reduced, _ = guarded(cut, history)
    if reduced != main:
        return "hold", "sensitive-to-exclusion"
    return main, "consistent"


def history_fixture(group, kind):
    """Separate synthetic metadata channel. Never derive revisions from observed output."""
    normal = (Epoch(0, 420, "A"),)
    changed = (Epoch(0, 180, "A"), Epoch(180, 210, "B"), Epoch(210, 420, "A"))
    return {(s, j): changed if kind == "pulse" or (kind == "rare" and j == 0) else normal
            for s in group for j in range(24)}


def guarded_counts(rows, m, metadata):
    c = Counter()
    require(metadata in ("complete", "unknown", "stale"), "invalid history mode")
    for group in GROUPS:
        for label in CASES:
            full = {s: rows[m, s, "all", label] for s in group}
            cut = {s: rows[m, s, "cut", label] for s in group}
            kind = label.split(":")[0] if metadata == "complete" else "constant"
            history = None if metadata == "unknown" else history_fixture(group, kind)
            answer, reason = screen(full, cut, history)
            if answer == "hold":
                c[reason] += 1
            elif label in SINGLE and label == answer:
                c[label[:-1]] += 1
            else:
                c["false"] += 1
    return c


def summary(rows, m, mode):
    counts = Counter()
    for group in GROUPS:
        for label in CASES:
            answer, reason = signature(rows, m, group, mode, label)
            if label in SINGLE:
                k = label[:-1]
                if answer == label:
                    counts[k] += 1
                elif answer != "hold":
                    counts["wrong"] += 1
                else:
                    counts[reason] += 1
            elif answer != "hold":
                tag = label.split(":")[0] if label in PULSES else "other"
                counts[tag] += 1
                if label in PULSES:
                    first = label.split(":")[1]
                    identical = all(rows[m, s, mode, label] == rows[m, s, mode, first] for s in group)
                    counts["identical" if identical else "different"] += 1
                    counts[tag + "_" + first[:-1]] += 1
    return counts


def load(root):
    return parse((root / "dual-689aa356.txt").read_text())


if __name__ == "__main__":
    data = load(Path(sys.argv[1]))
    for step in STEPS:
        for mode in MODES:
            print(step, mode, dict(summary(data, step, mode)))
        for metadata in ("complete", "unknown", "stale"):
            print(step, metadata, dict(guarded_counts(data, step, metadata)))
