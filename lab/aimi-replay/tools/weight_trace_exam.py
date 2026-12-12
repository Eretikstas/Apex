"""Generate and score the first synthetic WTRACE exam from public aggregate reports."""

import argparse
from decimal import Decimal
from pathlib import Path
import re

# These extremes are diagnostic stress inputs for the simulator, never patient settings.
# Each value targets exactly one preference. The middle values are the same in all arms.
SETTINGS = {
    "ACCE": ("WACC", "0.10", "0", "0.40"),
    "BRAKE": ("WBRK", "0.20", "0", "0.60"),
    "PP": ("WPP", "0.01", "0", "0.04"),
    "DURA": ("WDUR", "0.50", "0", "1.5"),
    "LOWER": ("WLOW", "0.15", "0", "0.60"),
    "HIGHER": ("WHIGH", "0.10", "0", "0.40"),
    "MIN": ("WMIN", "0.65", "0.35", "0.90"),
    "MAX": ("WMAX", "1.20", "1.05", "1.60"),
}
NEGATIVES = ("MEALX_0.7", "CANCH_96", "NOISE_0.12", "DRIFT_2", "TREAT_12")
PROFILE_LEARNERS = ("LEARNB5", "LBLOWMAX_6", "LBFILL2", "LBMIN_2", "LEARNDURA", "PCTCARD", "PCTMAX_100")


def replace(tokens, new):
    key = new.split("_", 1)[0] + "_"
    return [t for t in tokens if not t.startswith(key)] + [new]


def exam(reference, seeds):
    source = next(line for line in reference.splitlines() if line.startswith("Tokens: "))
    original = source.split("`")[1].split(",")
    assert "SEED_1" in original and "MEALX_1.4" in original
    base = ["SYNTH_56", *(t for t in original if t not in PROFILE_LEARNERS)]
    for key, mid, *_ in SETTINGS.values():
        base = replace(base, f"{key}_{mid}")
    for seed in seeds:
        tokens = replace(base, f"SEED_{seed}")
        yield ("control", seed, "", "", tokens)
        traced = tokens + ["WTRACE"]
        yield ("reference", seed, "", "", traced)
        for setting, (key, _, low, high) in SETTINGS.items():
            yield ("planted", seed, setting, "up", replace(traced, f"{key}_{low}"))
            yield ("planted", seed, setting, "down", replace(traced, f"{key}_{high}"))
        for negative in NEGATIVES:
            yield ("negative", seed, negative, "", replace(traced, negative))


def score(report, rows):
    summaries = {}
    diagnostics = {}
    index = None
    for line in report.splitlines():
        if match := re.match(r"^\|\s*(\d+)\s*\|", line):
            fields = [item.strip() for item in line.split("|")[1:-1]]
            if fields[2] == "success":
                summaries[int(fields[0])] = tuple(map(Decimal, fields[3:9]))
        if match := re.match(r"^## Job\s+(\d+)\b", line):
            index = int(match[1])
        if match := re.search(r"WTRACE (\w+): isfCycles=(\d+) decisionCycles=(\d+) .*diagnostic=(up|down|withheld)", line):
            if index is None:
                raise ValueError("No report job heading before WTRACE")
            diagnostics.setdefault(index, {})[match[1]] = (int(match[2]), int(match[3]), match[4])
    if len(summaries) != len(rows):
        raise ValueError(f"Expected {len(rows)} successful jobs, got {len(summaries)}")
    refs = {seed: i for i, (kind, seed, *_) in enumerate(rows) if kind == "reference"}
    for i, (kind, seed, *_) in enumerate(rows):
        if kind == "control" and summaries[i] != summaries[refs[seed]]:
            raise ValueError(f"WTRACE changed replay summary for seed {seed}")
        if kind != "control" and set(diagnostics.get(i, {})) != set(SETTINGS):
            raise ValueError(f"Missing WTRACE report in job {i}")
    print(f"Unchanged six published metrics in {len(refs)}/{len(refs)} on/off control pairs.")
    print("Setting | Jobs with changed decisions | Correct / oracle-positive | Oracle-inconclusive | Wrong tags")
    for setting in SETTINGS:
        exposed = sum(d[setting][1] > 0 for d in diagnostics.values())
        correct = positives = inconclusive = wrong = 0
        for i, (kind, seed, planted, expected, _) in enumerate(rows):
            if kind != "planted" or planted != setting:
                continue
            observed = {key: item[2] for key, item in diagnostics[i].items() if item[2] != "withheld"}
            before, restored = summaries[i], summaries[refs[seed]]
            safety = all(restored[j] <= before[j] for j in (0, 1, 4))
            improved = any(restored[j] < before[j] for j in (0, 1, 2, 4))
            no_high_worse = restored[2] <= before[2]
            if not (safety and improved and no_high_worse):
                inconclusive += 1
                wrong += len(observed)
                continue
            positives += 1
            right = observed.get(setting) == expected
            correct += right
            wrong += len(observed) - int(right)
        print(f"{setting} | {exposed}/{len(diagnostics)} | {correct}/{positives} | {inconclusive} | {wrong}")
    clean = [i for i, (kind, *_) in enumerate(rows) if kind in ("reference", "negative")]
    silent = sum(all(entry[2] == "withheld" for entry in diagnostics[i].values()) for i in clean)
    print(f"References and negative controls with all cards withheld: {silent}/{len(clean)}.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seeds", default="1,2,3")
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    seeds = [int(value) for value in args.seeds.split(",")]
    if not seeds or len(set(seeds)) != len(seeds) or not all(1 <= seed <= 3 for seed in seeds):
        parser.error("Use a unique list of CAL seeds from 1 to 3.")
    reference = Path(__file__).resolve().parents[1] / "results/run-46451196096.md"
    rows = list(exam(reference.read_text(), seeds))
    if args.report:
        score(args.report.read_text(), rows)
    else:
        print("# WTRACE first lab exam: fixed weights and matched controls, synthetic only.")
        print("|".join(",".join(row[-1]) for row in rows))


if __name__ == "__main__":
    main()
