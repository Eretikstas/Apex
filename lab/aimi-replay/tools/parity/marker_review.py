"""Model-internal LOWER channel evidence, never a causal or dosing decision."""
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
import sys
if __package__:
    from . import cadence_review as c
else:
    import cadence_review as c

INVALID = {f"{tag}:{k}" for tag in ("target-5.0","target5.0","offset")
           for k in ("base","LOWER-","LOWER+")}
CASES = c.prior.OPTIONS | INVALID


@dataclass(frozen=True)
class Evidence:
    used: int
    informative: int
    streams: int
    mask: int


def parse(text):
    rows = {}
    for line in text.splitlines():
        m,s,k,left,right = line.split()
        m,s = int(m),int(s)
        key = m,s,k
        c.require(m in c.STEPS and 12 <= s <= 19 and k in CASES and key not in rows,line)
        blocks = []
        for i,raw in enumerate((left,right)):
            b = Evidence(*map(int,raw.split(":")))
            c.require(b.used == c.expected(m,s,i) and 0 <= b.mask <= 7,line)
            c.require(0 <= b.streams <= min(12,b.informative) and
                      b.informative <= min(b.used,b.streams*(360//m)),line)
            c.require(not b.informative or b.mask in (0,1,2,4),line)
            blocks.append(b)
        rows[key] = tuple(blocks)
    c.require(len(rows) == 40*len(CASES),"incomplete grid")
    return rows


def channel(records):
    """Output concerns only the pre-limit bgIsf term. Other weights can vary concurrently."""
    if tuple(sorted(records)) not in c.GROUPS or any(len(p)!=2 for p in records.values()):
        return "hold"
    masks = {b.mask for pair in records.values() for b in pair}
    if len(masks)!=1 or min(sum(b.streams for b in side) for side in zip(*records.values())) < 3:
        return "hold"
    return {1:"LOWER-",2:"same",4:"LOWER+"}.get(masks.pop(),"hold")


def summary(rows,m):
    totals = Counter()
    for g in c.GROUPS:
        for k in sorted(CASES):
            answer = channel({s: rows[m,s,k] for s in g})
            if k in INVALID:
                totals["invalid_held" if answer == "hold" else "invalid_pass"] += 1
                continue
            truth = next((name for name in k.split("/") if name.startswith("LOWER")),"same")
            kind = "other" if truth=="same" else "pair" if "/" in k else "single"
            totals[kind if answer == truth else "held" if answer=="hold" else "wrong"] += 1
    return totals


if __name__ == "__main__":
    data = parse(Path(sys.argv[1]).read_text())
    for step in c.STEPS:
        print(step,dict(summary(data,step)))
