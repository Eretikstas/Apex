"""Audit synthetic cadence fixtures; never interpret real records or suggest settings."""
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
import sys

if __package__:
    from . import range_review as prior
else:
    import range_review as prior

require = prior.require
GROUPS = (tuple(range(12, 16)), tuple(range(16, 20)))
LABELS = prior.LABELS | {"activity", "offset", "drift"}
STEPS = range(1, 6)
WEIGHTS = ("ACCE", "BRAKE", "PP", "DURA", "LOWER", "HIGHER", "MIN", "MAX")


@dataclass(frozen=True)
class Record:
    ticks: int
    changed: int
    short: int
    full: int
    projected: int
    extended: int
    fits: frozenset

    def block(self, full):
        support, visible = (self.extended, self.full) if full else (self.projected, self.short)
        return prior.Block(self.ticks, support, self.changed, visible, self.fits)


@lru_cache(None)
def expected(step, series, side):
    return sum((t // 5 + j + series) % 5 != 0 and (j % 3 != 0 or t < 210)
               for t in range(60, 420, step) for j in range(side * 12, side * 12 + 12))


def block(text, step, s, side, label):
    n, changed, short, full, a, b, names = text.split(":")
    choices = [] if names == "." else names.split(",")
    require(sorted(set(choices)) == choices and set(choices) <= prior.OPTIONS, text)
    r = Record(*map(int, (n, changed, short, full, a, b)), frozenset(choices))
    require(r.ticks == expected(step, s, side) and 0 <= r.changed <= r.ticks, text)
    require(0 <= r.projected <= r.extended <= 12 and 0 <= r.short <= r.full <= r.ticks, text)
    require(r.extended - r.projected <= r.full - r.short, text)
    for streams, count in ((r.projected, r.short), (r.extended, r.full)):
        require(streams <= count <= streams * (360 // step), text)
    require(("base" in r.fits) == (r.changed == 0 and r.full == 0), text)
    if label in prior.OPTIONS:
        require(label in r.fits and r.full <= r.changed, text)
    return r


def parse(text, steps=STEPS):
    rows = {}
    for line in text.splitlines():
        raw, series, name, left, right = line.split()
        step, s = int(raw), int(series)
        key = step, s, name
        require(step in STEPS and step in steps and s in range(12, 20), line)
        require(name in LABELS and key not in rows, line)
        rows[key] = tuple(block(x, step, s, i, name) for i, x in enumerate((left, right)))
    require(len(rows) == len(steps) * 8 * len(LABELS), "incomplete cadence data")
    for (step, s, name), pair in rows.items():
        for i, r in enumerate(pair):
            for other in r.fits:
                require(rows[step, s, other][i] == r, "inconsistent equivalent candidates")
        if name.startswith("switch:"):
            require(pair == (rows[step, s, "base"][0], rows[step, s, name.split(":")[1]][1]), name)
    return rows


def summary(rows, step, full=True):
    data = {(s, step, name): tuple(r.block(full) for r in pair)
            for (k, s, name), pair in rows.items() if k == step}
    c = Counter()
    for g in GROUPS:
        for name in sorted(LABELS):
            answer, reason = prior.decide(data, g, step, name)
            if name in prior.SINGLES:
                if answer == name:
                    c["hit"] += 1
                    c[name[:-1]] += 1
                    # Necessary support only. No claim about survivor sets after deletion.
                    support = [sum(data[s, step, name][i].streams for s in g) for i in (0, 1)]
                    if min(support) == 3:
                        c["at_threshold"] += 1
                        c["threshold_" + name[:-1]] += 1
                elif answer != "hold":
                    c["wrong"] += 1
                else:
                    c["held"] += 1
                    c[reason] += 1
                for s in g:
                    c["reverts"] += 1
                    if prior.decide(data, g, step, name, s)[0] != "hold":
                        c["false_revert"] += 1
            else:
                c["controls"] += 1
                if answer != "hold":
                    c["false_control"] += 1
        mixed = prior.transient(data, g, step)
        c["intermittent"] += mixed["total"]
        c["false_intermittent"] += mixed["strict"]
        c["pooled_intermittent"] += mixed["pooled"]
    c["ticks"] = sum(b.ticks for s in range(12, 20) for b in data[s, step, "base"])
    c["false"] = c["false_control"] + c["false_revert"] + c["false_intermittent"]
    return c


def load(root):
    return parse("".join((root / f"cadence-{step}-689aa356.txt").read_text() for step in STEPS))


if __name__ == "__main__":
    data = load(Path(sys.argv[1]))
    for step in STEPS:
        print(step, "projection", dict(summary(data, step, False)))
        print(step, "full", dict(summary(data, step)))
