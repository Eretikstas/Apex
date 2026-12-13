"""Offline joins of disjoint synthetic series. No mid-series history splicing."""
from collections import Counter
from itertools import product
from pathlib import Path
import sys

if __package__:
    from . import cadence_review as audit
else:
    import cadence_review as audit


def stress(data):
    blocks = {k: tuple(b.block(True) for b in pair) for k, pair in data.items()}
    c = Counter()
    for schedule in product(audit.STEPS, repeat=4):
        if len(set(schedule)) == 1:
            continue
        c["schedules"] += 1
        for g in audit.GROUPS:
            for label in audit.LABELS:
                records = {s: blocks[m, s, label] for s, m in zip(g, schedule)}
                answer, reason = audit.prior.identify(records)
                if label in audit.prior.SINGLES:
                    c["single"] += 1
                    if answer == label:
                        c["hit"] += 1
                        c[label[:-1]] += 1
                    elif answer == "hold":
                        c["held"] += 1
                        c[reason] += 1
                    else:
                        c["wrong"] += 1
                else:
                    c["controls"] += 1
                    if answer != "hold":
                        c["false"] += 1
    return c


def cross_context(data):
    # For one of four series a different single parameter or a context-only
    # disturbance replaces the seeded change. No continuous-loop inference.
    controls = {"activity", "offset", "drift", "carbs", "iob", "basal"}
    c = Counter()
    for m in audit.STEPS:
        for g in audit.GROUPS:
            for orig in audit.prior.SINGLES:
                normal = {s: tuple(b.block(True) for b in data[m, s, orig]) for s in g}
                for replacement in (audit.prior.SINGLES - {orig}) | controls:
                    for s in g:
                        records = normal.copy()
                        records[s] = tuple(b.block(True) for b in data[m, s, replacement])
                        c[m, "tests"] += 1
                        if audit.prior.identify(records)[0] != "hold":
                            c[m, "false"] += 1
    return c


if __name__ == "__main__":
    rows = audit.load(Path(sys.argv[1]))
    print(dict(stress(rows)))
    print(dict(cross_context(rows)))
