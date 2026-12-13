"""Offline diagnostic only. Candidate compatibility never implies causal attribution."""
from collections import Counter
from pathlib import Path
import sys
if __package__:
    from . import cadence_review as c
else:
    import cadence_review as c

RARE = {f"rare:{j}:{a}:{b}" for j in (0, 7, 13, 23)
        for p in ("PP+", "PP-") for l in ("LOWER+", "LOWER-")
        for a,b in ((p,l),(l,p))}


def parse(text, steps=c.STEPS):
    plain, rare = [], {}
    for line in text.splitlines():
        raw, series, name, left, right = line.split()
        if not name.startswith("rare:"):
            plain.append(line)
            continue
        m, s = int(raw), int(series)
        key = m, s, name
        c.require(name in RARE and m in steps and s in range(12, 20) and key not in rare, line)
        rare[key] = tuple(c.block(x, m, s, i, name) for i, x in enumerate((left, right)))
    rows = c.parse("\n".join(plain), steps)
    c.require(len(rare) == len(steps)*8*len(RARE), "missing mixed scenario")
    for (m,s,name), halves in rare.items():
        _, j, first, _ = name.split(":")
        unaffected = 1 - int(j)//12
        c.require(halves[unaffected] == rows[m,s,first][unaffected], name)
    return rows, rare


def mixed(rows, rare, m):
    totals = Counter()
    for g in c.GROUPS:
        for name in sorted(RARE):
            records = {s: tuple(b.block(True) for b in rare[m,s,name]) for s in g}
            first = name.split(":")[2]
            same = all(rare[m,s,name] == rows[m,s,first] for s in g)
            totals["same"] += same
            answer, _ = c.prior.identify(records)
            if answer != "hold":
                totals[answer[:-1]] += 1
                totals["same_hit"] += same
    return totals


if __name__ == "__main__":
    rows, rare = parse(Path(sys.argv[1]).read_text())
    for step in c.STEPS:
        stats = c.summary(rows, step)
        print(step, *[stats[k] for k in c.WEIGHTS], stats["hit"], stats["wrong"], stats["false"],
              dict(mixed(rows, rare, step)))
