"""Audit synthetic LOWER observations. No patient or therapy output."""
from collections import Counter
from dataclasses import replace
from pathlib import Path
import sys

if __package__:
    from . import range_review as prior
else:
    import range_review as prior

NAMES = ("LOWER-", "LOWER+")
GROUPS = tuple(tuple(range(i, i + 4)) for i in range(0, 20, 4))
EARLY = ("sameFactor", "combined", "limits", "isfRound")
OUTPUT = ("projected", "durationOnly", "rateOnly")
MASK = ("differentPath", "durationRound", "durationLimit", "durationConverged",
        "rateConverged", "rateRound", "sameRequest")
EXITS = set("984 992 1002 1011 1014 1042 1046 1063 1068 1087 1090 1101 1104 1118 1121 1236 1251 1256 1261 1266".split())
BRANCHES = {f"branch{a}_{b}" for a in EXITS for b in EXITS}
FIELDS = {"ticks", "isf", *EARLY, *OUTPUT, *MASK} | BRANCHES
require = prior.require


def retained(s, side, cadence):
    require(cadence in (3, 5), "unsupported cadence")
    return sum((minute // 5 + stream + s) % 5 != 0 and (stream % 3 != 0 or minute < 210)
               for stream in range(12 * side, 12 * side + 12)
               for minute in range(60, 420, cadence))


def parse(text, cadence=5):
    per_stream = 360 // cadence
    rows = {}
    for line in text.splitlines():
        raw, name, side, quality, p, f, *fields = line.split()
        s, side, p, f = map(int, (raw, side, p, f))
        key = s, name, side, quality
        require(s in range(20) and name in NAMES and side in (0, 1), line)
        require(quality in ("kept", "lost") and key not in rows, line)
        r = Counter()
        for item in fields:
            k, val = item.split("=")
            require(k in FIELDS and k not in r and int(val) > 0, line)
            r[k] = int(val)
        n = retained(s, side, cadence)
        require(r["ticks"] == (n if quality == "kept" else 12 * per_stream - n), line)
        require(r["ticks"] == r["isf"] + sum(r[k] for k in EARLY), line)
        require(r["isf"] == sum(r[k] for k in OUTPUT + MASK), line)
        require(r["isf"] == sum(v for k, v in r.items() if k.startswith("branch")), line)
        require(0 <= p <= f <= 12 and p <= r["projected"] <= p * per_stream, line)
        require(f <= sum(r[k] for k in OUTPUT) <= f * per_stream, line)
        require(f - p <= r["durationOnly"] + r["rateOnly"], line)
        r["shortStreams"], r["fullStreams"] = p, f
        rows[key] = r
    require(len(rows) == 160, "incomplete LOWER fixture")
    return rows


def reconcile(rows, earlier):
    for s in range(20):
        for k in NAMES:
            for i in (0, 1):
                kept = rows[s, k, i, "kept"]
                all_obs = kept + rows[s, k, i, "lost"]
                for mode, r in (("both", kept), ("isf", all_obs)):
                    b = earlier[s, mode, k][i]
                    require((b.ticks, b.changed, b.visible) == (r["ticks"], r["isf"], r["projected"]),
                            f"prior disagrees {s} {k} {i} {mode}")
                    if mode == "both":
                        require(b.streams == kept["shortStreams"], "support differs")


def totals(rows, group, name, side=None):
    return sum((r for (s, k, i, q), r in rows.items()
                if s in group and k == name and q == "kept" and (side is None or i == side)), Counter())


def support(rows, group, name, field):
    return tuple(totals(rows, group, name, i)[field] for i in (0, 1))


def retrospective(rows, earlier, group, name):
    """Known synthetic single-change trials only. Keep all prior candidate vetoes."""
    require(group in GROUPS and name in NAMES, "no prior comparison")
    pairs = {}
    for s in group:
        pair = earlier[s, "both", name]
        pairs[s] = tuple(replace(block, streams=rows[s, name, i, "kept"]["fullStreams"])
                         for i, block in enumerate(pair))
    return prior.identify(pairs)


def control_bound(earlier):
    """Worst-case test: could extra stream support alone admit any known control?

    This upper bound assumes every curve has a response. It never adds candidates.
    No duration data for controls are claimed or needed for this negative test.
    """
    boosted = {key: tuple(replace(b, streams=12) for b in pair)
               for key, pair in earlier.items() if key[1] == "both"}
    out = Counter()
    for group in GROUPS:
        c = prior.audit(boosted, group, "both")
        out["ordinary"] += c["false_control"]
        out["revert"] += c["false_revert"]
        out["intermittent"] += prior.transient(boosted, group, "both")["strict"]
    return out


def load(root):
    data = parse((root / "lower-689aa356.txt").read_text())
    earlier = prior.parse("".join((root / f"ranges-{i}-689aa356.txt").read_text() for i in range(5)),
                          series=range(20))
    reconcile(data, earlier)
    return data, earlier


if __name__ == "__main__":
    data, earlier = load(Path(sys.argv[1]))
    for g in GROUPS:
        for label in NAMES:
            t = totals(data, g, label)
            old = prior.decide(earlier, g, "both", label)
            extra = retrospective(data, earlier, g, label)
            print(g[0], label, t["ticks"], t["isf"], t["projected"], t["durationOnly"], t["rateOnly"],
                  support(data, g, label, "shortStreams"), support(data, g, label, "fullStreams"), old, extra)
    for start, stop in ((0, 12), (12, 20), (0, 20)):
        print(start, stop, sum((totals(data, range(start, stop), k) for k in NAMES), Counter()))
    print("control bound", control_bound(earlier))
