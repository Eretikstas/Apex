"""Diagnostic replay only. Compare equally sized fixed panels without tuning cutoffs."""
from collections import Counter
from pathlib import Path
import sys
if __package__:
    from .current_review import c, RARE
else:
    from current_review import c, RARE

require = c.require
ARMS = ("LOWER-", "LOWER+", "PP-", "PP+")
PAIRS = {p + "/" + l for p in ARMS[2:] for l in ARMS[:2]}
LABELS = RARE | PAIRS | set(ARMS) | {"base"}
DESIGNS = range(5)


def parse(text, steps=c.STEPS):
    rows = {}
    for line in text.splitlines():
        d,m,s,k,left,right = line.split()
        d,m,s = int(d),int(m),int(s)
        key = d,m,s,k
        require(d in DESIGNS and m in steps and m in c.STEPS and 12 <= s <= 19, line)
        require(key not in rows and k in LABELS, line)
        blocks = []
        for i, raw in enumerate((left,right)):
            n,x,y,z,f = raw.split(":")
            n,x,y,z = map(int,(n,x,y,z))
            names = [] if f == "." else f.split(",")
            fits = frozenset(names)
            require(n == c.expected(m,s,i) and 0 <= z <= min(y,12) and y <= x <= n, line)
            require(y <= z * (360//m) and names == sorted(fits) and fits <= c.prior.OPTIONS, line)
            require(("base" in fits) == (x == 0) and (k in RARE or k in fits), line)
            blocks.append(c.prior.Block(n,z,x,y,fits))
        rows[key] = tuple(blocks)
    require(len(rows) == len(steps)*len(DESIGNS)*8*len(LABELS), "incomplete design")
    for (d,m,s,k), blocks in rows.items():
        if k in RARE:
            _,j,first,_ = k.split(":")
            i = 1-int(j)//12
            require(blocks[i] == rows[d,m,s,first][i], "unaffected half changed")
    return rows


def merge(panels):
    # Identical design ids must not count twice. The fixture labels never enter identify().
    if len(panels) not in (1,2) or not set(panels) <= set(DESIGNS):
        return "hold","invalid-panel"
    groups = list(panels.values())
    if any(tuple(sorted(g)) not in c.GROUPS or g.keys() != groups[0].keys() for g in groups):
        return "hold","incomplete"
    if len(groups) == 1:
        return c.prior.identify(groups[0])
    if groups[0] == groups[1]:
        return "hold","duplicate"
    joined = {}
    for s in groups[0]:
        parts = [g[s] for g in groups]
        if any(len(pair) != 2 or len(pair[0].fits & pair[1].fits) != 1 or
               "base" in pair[0].fits & pair[1].fits for pair in parts):
            return "hold","local-ambiguity"
        joined[s] = tuple(c.prior.Block(a.ticks+b.ticks, a.streams+b.streams, a.changed+b.changed,
                                        a.visible+b.visible, a.fits & b.fits) for a,b in zip(*parts))
    return c.prior.identify(joined)


def signature(rows,m,g,designs,labels):
    require(len(designs)==len(labels) and len(set(designs))==len(designs), "duplicate or missing panel")
    return merge({d:{s:rows[d,m,s,k] for s in g} for d,k in zip(designs,labels)})[0]


def report(rows, m, designs):
    out = Counter()
    for g in c.GROUPS:
        for k in sorted(LABELS):
            answer = signature(rows,m,g,designs,[k]*len(designs))
            if k in ARMS:
                if answer == k:
                    out[k[:-1]] += 1
                elif answer != "hold":
                    out["wrong"] += 1
            elif k in RARE:
                if answer != "hold":
                    out["mixed"] += 1
                if len(designs) == 2:
                    first = k.split(":")[2]
                    for labels in ((first,k),(k,first)):
                        if signature(rows,m,g,designs,labels) != "hold":
                            out["one"] += 1
            elif answer != "hold":
                out["static"] += 1
    return out


if __name__ == "__main__":
    data = parse(Path(sys.argv[1]).read_text())
    for step in c.STEPS:
        for design in DESIGNS:
            for ids in ([(0,)] if not design else [(design,), (0,design)]):
                print(step, ids, dict(report(data,step,ids)))
