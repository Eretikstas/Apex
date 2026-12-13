"""Offline-only experiment. Two fixed synthetic panels, no dosing recommendations."""
from collections import Counter
from pathlib import Path
import sys
if __package__:
    from . import dual_review as d
else:
    import dual_review as d


def verified(group, minutes, captures):
    """Match immutable calculation stamps to stored stamps for every scheduled tick.
    A stamp is (monotonic settings generation, effective configuration digest).
    Captures must come from the calculation and persistence boundaries separately.
    """
    if type(minutes) is not int or minutes not in d.STEPS or group not in d.GROUPS:
        return False
    if not captures or set(captures) != {(s, j) for s in group for j in range(24)}:
        return False
    common = None
    clock = range(0, 420, minutes)
    for events in captures.values():
        if not isinstance(events, (list, tuple)) or len(events) != len(clock):
            return False
        for t, event in zip(clock, events):
            if not isinstance(event, tuple) or len(event) != 3:
                return False
            tick, used, stored = event
            if type(tick) is not int or tick != t:
                return False
            for stamp in (used, stored):
                if not isinstance(stamp, tuple) or len(stamp) != 2:
                    return False
                generation, digest = stamp
                if type(generation) is not int or generation < 0 or not isinstance(digest, str) or not digest.strip():
                    return False
            if common is None:
                common = used
            if used != stored or used != common:
                return False
    return True


def fixture(group, m, change, stale=False):
    a, b = (1, "A"), (2, "B")
    def capture(j):
        return [(t, b, a if stale else b) if change and j == 0 and 180 <= t < 210
                else (t, a, a) for t in range(0, 420, m)]
    stable, rare = capture(1), capture(0)
    return {(s, j): rare if j == 0 else stable for s in group for j in range(24)}


def pool(left, right):
    """Only for the two predeclared disjoint synthetic panels."""
    d.require(left.keys() == right.keys() and left != right, "missing or repeated panel")
    return pool_blocks(left, right)


def pool_blocks(left, right):
    result = {}
    for key, pair in left.items():
        merged = []
        for a, b in zip(pair, right[key]):
            # Local uniqueness is checked on the original blocks in decide().
            merged.append(d.Block(a.ticks+b.ticks, a.changed+b.changed, a.visible+b.visible,
                                  a.streams+b.streams, a.clean+b.clean, a.fits & b.fits))
        result[key] = tuple(merged)
    return result


def decide(panels, merged, m, group, label, logs):
    if len(logs) != 2 or not all(logs) or logs[0] != logs[1]:
        return "hold"
    for mode in ("all", "cut"):
        for panel in panels:
            records = {s: panel[m, s, mode, label] for s in group}
            # Permit more evidence only for weak support, never for a competing fit.
            if any(len(a.fits & b.fits) != 1 or "base" in a.fits & b.fits
                   for a, b in records.values()):
                return "hold"
    views = [{s: merged[m, s, mode, label] for s in group} for mode in ("all", "cut")]
    # The synthetic epoch is only an adapter for screen after both stamp checks.
    return d.screen(*views, d.history_fixture(group, "constant"))[0]


def stamp(group, m, captures):
    return captures[group[0], 0][0][1] if verified(group, m, captures) else None


def audit(panels):
    merged = pool(*panels)
    for m in d.STEPS:
        counts = Counter()
        for group in d.GROUPS:
            good = stamp(group, m, fixture(group, m, False))
            mismatch = stamp(group, m, fixture(group, m, True, True))
            for label in sorted(d.CASES):
                answer = decide(panels, merged, m, group, label, (good, good))
                if label in d.SINGLE:
                    if answer == label:
                        counts[label[:-1]] += 1
                    elif answer != "hold":
                        counts["wrong"] += 1
                elif answer != "hold":
                    counts[label.split(":")[0] if label in d.PULSES else "other"] += 1
                if label.startswith("rare:"):
                    if decide(panels, merged, m, group, label, (good, mismatch)) != "hold":
                        counts["mismatch"] += 1
            # A hidden change in just one panel. Relabel one fixture only,
            # without changing the observation or telling the scorer which one.
            for label in sorted(d.PULSES):
                if not label.startswith("rare:"):
                    continue
                single = label.split(":")[1]
                for i in range(2):
                    other = panels[1-i]
                    copy = {}
                    for series in group:
                        for mode in ("all", "cut"):
                            copy[m, series, mode, label] = other[m, series, mode, single]
                    mixed = {k: panels[i][k] for k in copy}, copy
                    joint = pool_blocks(*mixed)
                    if decide(mixed, joint, m, group, label, (good, good)) != "hold":
                        counts["one_panel"] += 1
        yield m, counts


if __name__ == "__main__":
    root = Path(sys.argv[1])
    panels = d.load(root), d.parse((root / "extra-689aa356.txt").read_text())
    for step, stats in audit(panels):
        print(step, dict(stats))
