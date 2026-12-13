"""One fixed follow-up on disjoint synthetic curves. Never combine intervals or arms."""
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
import sys

if __package__:
    from . import cadence_review as audit
else:
    import cadence_review as audit

require = audit.require
LOWER = ("LOWER-", "LOWER+")
SPEEDS = ("1.0", "0.5")
VALIDATION = (*SPEEDS, "0.0")


@dataclass(frozen=True)
class Evidence:
    ticks: int
    changed: int
    affected: int
    short: int
    full: int
    streams: int
    fits: frozenset


def parse(text, steps=audit.STEPS, speeds=SPEEDS):
    rows = {}
    for line in text.splitlines():
        m, speed, series, side, label, n, changed, affected, short, full, support, opts = line.split()
        m, s, i = int(m), int(series), int(side)
        k = m, speed, s, i, label
        require(m in steps and m in audit.STEPS and speed in speeds and k not in rows, line)
        require(s in range(12, 20) and i in (0, 1) and label in LOWER, line)
        names = opts.split(",")
        r = Evidence(*map(int, (n, changed, affected, short, full, support)), frozenset(names))
        require(r.ticks == audit.expected(m, s, i), line)
        require(names == sorted(r.fits) and label in r.fits and r.fits <= audit.prior.OPTIONS, line)
        require(0 <= r.short <= r.full <= r.changed <= r.ticks, line)
        require(0 <= r.streams <= r.affected <= 12, line)
        require(r.affected <= r.changed <= r.affected * (360 // m), line)
        require(r.streams <= r.full <= r.streams * (360 // m), line)
        require(r.affected - r.streams <= r.changed - r.full, line)
        require(("base" in r.fits) == (r.changed == 0), line)
        rows[k] = r
    require(len(rows) == len(steps) * 32 * len(speeds), "incomplete extension")
    return rows


@dataclass(frozen=True)
class Decision:
    answer: str
    reason: str
    support: tuple


@dataclass(frozen=True)
class Input:
    step: int
    phase: str
    series: int
    side: int
    ticks: int
    streams: int
    fits: frozenset


def assess(first, second=None):
    """Inference sees only compatible alternatives and distinct stream counts."""
    if tuple(sorted(first)) not in audit.GROUPS or (second is not None and second.keys() != first.keys()):
        return Decision("hold", "incomplete", ())
    agreed = None
    support = [0, 0]
    step = None
    phases = (first,) if second is None else (first, second)
    for index, phase in enumerate(phases):
        arm = None
        halves = [set(audit.prior.OPTIONS), set(audit.prior.OPTIONS)]
        for s, pair in phase.items():
            if len(pair) != 2 or any(not 0 <= b.streams <= 12 for b in pair):
                return Decision("hold", "invalid", ())
            for i, b in enumerate(pair):
                step = b.step if step is None else step
                arm = b.phase if arm is None else arm
                if (b.step != step or step not in audit.STEPS or b.series != s or b.side != i or
                        b.phase != arm or arm not in (*VALIDATION, "original") or
                        b.ticks != audit.expected(step, s, i) or (index and arm == "original") or
                        (len(phases) == 2 and not index and arm != "original")):
                    return Decision("hold", "provenance", ())
            local = pair[0].fits & pair[1].fits
            if len(local) != 1 or not local <= set(LOWER):
                return Decision("hold", "local", ())
            answer = next(iter(local))
            if agreed is not None and agreed != answer:
                return Decision("hold", "conflict", ())
            agreed = answer
            for i, b in enumerate(pair):
                halves[i].intersection_update(b.fits)
                support[i] += b.streams
        if any(fits != {agreed} for fits in halves):
            return Decision("hold", "ambiguous", ())
    if min(support) < 3:
        return Decision("hold", "weak", tuple(support))
    return Decision(agreed, "threshold" if min(support) == 3 else "supported", tuple(support))


def original(rows, m, group, label):
    return {s: tuple(Input(m, "original", s, i, b.ticks, b.extended, b.fits)
                     for i, b in enumerate(rows[m, s, label])) for s in group}


def followup(rows, m, speed, group, label):
    def get(s, i):
        b = rows[m, speed, s, i, label]
        return Input(m, speed, s, i, b.ticks, b.streams, b.fits)
    return {s: tuple(get(s, i) for i in (0, 1)) for s in group}


def compare(base, extra, speeds=SPEEDS):
    for m in audit.STEPS:
        for group in audit.GROUPS:
            for label in LOWER:
                first = original(base, m, group, label)
                before = assess(first)
                expected = audit.prior.identify(first)[0]
                require(before.answer == expected, "baseline mismatch")
                for speed in speeds:
                    second = followup(extra, m, speed, group, label)
                    yield m, group[0], label, speed, before, assess(second), assess(first, second)


def controls(base, extra, speeds=SPEEDS):
    # Negative joins use actual blocks. No new continuous time histories are claimed.
    c = Counter()
    for m in audit.STEPS:
        for g in audit.GROUPS:
            for speed in speeds:
                for k in LOWER:
                    first = original(base, m, g, k)
                    second = followup(extra, m, speed, g, k)
                    other = followup(extra, m, speed, g, LOWER[1 - LOWER.index(k)])
                    for s in g:
                        c["flip"] += 1
                        c["false"] += assess(first, {**second, s: other[s]}).answer != "hold"
                    for name in audit.LABELS - set(LOWER):
                        c["mixed"] += 1
                        c["false"] += assess(original(base, m, g, name), second).answer != "hold"
    return c


def load(root):
    return audit.load(root), parse((root / "lower-followup-689aa356.txt").read_text())


def load_validation(root):
    return audit.load(root), parse((root / "lower-validation-689aa356.txt").read_text(), speeds=VALIDATION)


def summary(comparisons):
    c = Counter()
    for m, g, label, speed, before, extra, combined in comparisons:
        for phase, d in (("initial", before), ("fresh", extra), ("joint", combined)):
            result = "hold" if d.answer == "hold" else "hit" if d.answer == label else "wrong"
            c[m, speed, phase, result] += 1
            if d.reason == "threshold":
                c[m, speed, phase, "edge"] += 1
    return c


def show(base, extra, speeds):
    c = summary(compare(base, extra, speeds))
    for m in audit.STEPS:
        for speed in speeds:
            print(m, speed, *(tuple(c[m, speed, phase, k] for k in ("hit", "hold", "wrong", "edge"))
                             for phase in ("initial", "fresh", "joint")))
    print(dict(controls(base, extra, speeds)))


if __name__ == "__main__":
    show(*load(Path(sys.argv[1])), SPEEDS)
    show(*load_validation(Path(sys.argv[1])), VALIDATION)
