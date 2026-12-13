"""Reconcile the 3-minute diagnostic and independent sensitivity-only rival scan."""
from pathlib import Path
import sys

if __package__:
    from . import lower_review as low
else:
    import lower_review as low

require = low.require


def parse(text, rows):
    choices = {}
    for line in text.splitlines():
        raw, name, side, ticks, encoded = line.split()
        s, side = int(raw), int(side)
        k = s, name, side
        require(s in range(20) and side in (0, 1) and k not in choices, line)
        require(name in ("base", *low.NAMES) and int(ticks) == low.retained(s, side, 3), line)
        labels = encoded.split(",")
        options = frozenset(labels)
        require(len(options) == len(labels) and name in options and options <= low.prior.OPTIONS, line)
        choices[k] = options
    require(len(choices) == 120, "missing candidate data")
    for (s, name, side), labels in choices.items():
        if name != "base":
            r = rows[s, name, side, "kept"]
            require(("base" in labels) == (r["isf"] == 0), "baseline disagreement")
            require((name in choices[s, "base", side]) == ("base" in labels), "asymmetric match")
    return choices


def check(rows, choices, group, name, full):
    require(group in low.GROUPS and name in low.NAMES, "unexpected comparison")
    records = {}
    for s in group:
        pair = []
        for i in (0, 1):
            t = rows[s, name, i, "kept"]
            streams = t["fullStreams" if full else "shortStreams"]
            visible = t["projected"] + (t["durationOnly"] + t["rateOnly"] if full else 0)
            pair.append(low.prior.Block(t["ticks"], streams, t["isf"], visible, choices[s, name, i]))
        records[s] = tuple(pair)
    return low.prior.identify(records)


def load(root):
    data = low.parse((root / "three-689aa356.txt").read_text(), 3)
    candidates = parse((root / "three-fit-689aa356.txt").read_text(), data)
    return data, candidates


if __name__ == "__main__":
    data, choices = load(Path(sys.argv[1]))
    for g in low.GROUPS:
        for name in low.NAMES:
            print(g[0], name, low.support(data, g, name, "shortStreams"),
                  low.support(data, g, name, "fullStreams"),
                  check(data, choices, g, name, False), check(data, choices, g, name, True))
