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
PAIRED_NEGATIVES = ("UNLOG_30", "COMPRESS_2", "PROFX_0.8")
PROFILE_LEARNERS = ("LEARNB5", "LBLOWMAX_6", "LBFILL2", "LBMIN_2", "LEARNDURA", "PCTCARD", "PCTMAX_100")


def replace(tokens, new):
    key = new.split("_", 1)[0] + "_"
    return [t for t in tokens if not t.startswith(key)] + [new]


def exam(reference, seeds, paired=False, compatibility=None):
    source = next(line for line in reference.splitlines() if line.startswith("Tokens: "))
    original = source.split("`")[1].split(",")
    assert "SEED_1" in original and "MEALX_1.4" in original
    base = ["SYNTH_56", *(t for t in original if t not in PROFILE_LEARNERS)]
    for key, mid, *_ in SETTINGS.values():
        base = replace(base, f"{key}_{mid}")
    if paired:
        base.append("WPAIR")
    for seed in seeds:
        tokens = replace(base, f"SEED_{seed}")
        yield ("control", seed, "", "", tokens)
        traced = tokens + ["WTRACE"]
        yield ("reference", seed, "", "", traced)
        for setting, (key, _, low, high) in SETTINGS.items():
            yield ("planted", seed, setting, "up", replace(traced, f"{key}_{low}"))
            yield ("planted", seed, setting, "down", replace(traced, f"{key}_{high}"))
        for negative in NEGATIVES + (PAIRED_NEGATIVES if paired else ()):
            yield ("negative", seed, negative, "", replace(traced, negative))
    if compatibility is not None:
        source = next(line for line in compatibility.splitlines() if line.startswith("Tokens: "))
        legacy = ["SYNTH_56", *source.split("`")[1].split(",")]
        if "CTRL13A" not in legacy or "WPAIR" in legacy:
            raise ValueError("Invalid repository compatibility control")
        yield ("compatibility", 1, "", "", legacy)


def read_report(report):
    summaries = {}
    diagnostics = {}
    controls = {}
    tokens = {}
    schedules = {}
    body_safety = {}
    ticks = {}
    index = None
    for line in report.splitlines():
        if match := re.match(r"^\|\s*(\d+)\s*\|", line):
            fields = [item.strip() for item in line.split("|")[1:-1]]
            if fields[2] == "success":
                summaries[int(fields[0])] = tuple(map(Decimal, fields[3:9]))
                controls[int(fields[0])] = fields[9]
        if match := re.match(r"^## Job\s+(\d+)\b", line):
            index = int(match[1])
        if match := re.match(r"^Tokens: `([^`]+)`$", line):
            tokens[index] = match[1].split(",")
        if match := re.search(r"AIMI replay: (\d+) ticks, (\d+) failed", line):
            ticks[index] = tuple(map(int, match.groups()))
        if match := re.search(r"WPAIR minutes=(\d+) noiseHash=(-?\d+)", line):
            schedules[index] = tuple(map(int, match.groups()))
        if match := re.search(
            r"WPAIR safety: samples=(\d+) low=(\d+) severe=(\d+) high=(\d+) "
            r"lowEpisodes=(\d+) longestSevere=(\d+) treatment=([\d.]+)", line
        ):
            body_safety[index] = tuple(map(Decimal, match.groups()))
        if match := re.search(r"WTRACE (\w+): isfCycles=(\d+) decisionCycles=(\d+) .*diagnostic=(up|down|withheld)", line):
            if index is None:
                raise ValueError("No report job heading before WTRACE")
            diagnostics.setdefault(index, {})[match[1]] = (int(match[2]), int(match[3]), match[4])
    return summaries, diagnostics, controls, tokens, schedules, body_safety, ticks


def score(report, rows):
    summaries, diagnostics, controls, tokens, schedules, body_safety, ticks = read_report(report)
    if len(summaries) != len(rows):
        raise ValueError(f"Expected {len(rows)} successful jobs, got {len(summaries)}")
    refs = {seed: i for i, (kind, seed, *_) in enumerate(rows) if kind == "reference"}
    for i, (kind, seed, setting, _, expected_tokens) in enumerate(rows):
        if ticks.get(i) != (56 * 288, 0):
            raise ValueError(f"Unverified or failed replay ticks in job {i}: {ticks.get(i)}")
        if tokens.get(i) != [t for t in expected_tokens if not t.startswith("SYNTH_")]:
            raise ValueError(f"Run inputs do not match the exam in job {i}")
        if "WPAIR" in expected_tokens:
            if i not in body_safety or body_safety[i][0] != 28 * 288:
                raise ValueError(f"Incomplete simulated true-glucose safety results in job {i}")
            if kind == "control" and body_safety[i] != body_safety.get(refs[seed]):
                raise ValueError(f"WTRACE changed true-glucose safety results in job {i}")
            if i not in schedules or schedules[i][0] != 56 * 1440:
                raise ValueError(f"Incomplete paired disturbance schedule in job {i}")
            if not setting.startswith("NOISE_") and schedules[i] != schedules.get(refs[seed]):
                raise ValueError(f"Different paired disturbance draws in job {i}")
        if kind == "control" and summaries[i] != summaries[refs[seed]]:
            raise ValueError(f"WTRACE changed replay summary for seed {seed}")
        if kind == "compatibility" and controls.get(i) != "PASS":
            raise ValueError("Repository CTRL13A compatibility control failed")
        if kind not in ("control", "compatibility") and set(diagnostics.get(i, {})) != set(SETTINGS):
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
            if body_safety:
                before_true, restored_true = body_safety[i][1:], body_safety[refs[seed]][1:]
                safety &= all(a <= b for a, b in zip(restored_true, before_true))
                improved &= any(a < b for a, b in zip(restored_true, before_true))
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



def shadow_exam(reference, seeds, compatibility):
    for kind, seed, setting, direction, tokens in exam(reference, seeds, True, compatibility):
        if kind == "compatibility":
            yield (kind, seed, setting, direction, tokens)
            continue
        selected = kind == "reference" or (setting, direction) in (("PP", "up"), ("MAX", "down"))
        selected |= kind == "negative" and setting in ("UNLOG_30", "COMPRESS_2")
        if selected:
            yield ("original", seed, setting, direction, tokens)
            yield ("shadow", seed, setting, direction, tokens + ["WSHADOW"])


def score_shadow(report, rows):
    summaries, diagnostics, controls, tokens, schedules, body_safety, ticks = read_report(report)
    if len(summaries) != len(rows):
        raise ValueError(f"Expected {len(rows)} successful jobs, got {len(summaries)}")
    pairs = 0
    withheld = 0
    for i, (kind, seed, setting, _, expected) in enumerate(rows):
        if ticks.get(i) != (56 * 288, 0) or tokens.get(i) != expected[1:]:
            raise ValueError(f"Wrong inputs or incomplete ticks for job {i}")
        if kind == "compatibility":
            if controls.get(i) != "PASS":
                raise ValueError("Repository CTRL13A compatibility control failed")
            continue
        if set(diagnostics.get(i, {})) != set(SETTINGS) or schedules.get(i, (0,))[0] != 56 * 1440:
            raise ValueError(f"Missing command or disturbance evidence for job {i}")
        if body_safety.get(i, (0,))[0] != 28 * 288:
            raise ValueError(f"Missing true-glucose evidence for job {i}")
        if kind == "shadow":
            if rows[i - 1][-1] != expected[:-1]:
                raise ValueError(f"Unmatched reference for shadow job {i}")
            if any(field[i] != field[i - 1] for field in (summaries, schedules, body_safety)):
                raise ValueError(f"Shadow changed the paired replay for seed {seed}, case {setting or 'reference'}")
            pairs += 1
            base = {k: v[2] for k, v in diagnostics[i-1].items() if v[2] != "withheld"}
            trial = {k: v[2] for k, v in diagnostics[i].items() if v[2] != "withheld"}
            if any(base.get(k) != direction for k, direction in trial.items()):
                raise ValueError(f"Shadow created unsupported attribution in job {i}")
            withheld += not trial
    blocked = re.findall(r"^AIMI audit WTRACE episodes: .*blocked-shadow-command-mismatch=(\d+)", report, re.M)
    print(f"Exact outcome agreement in {pairs}/{pairs} original/shadow pairs; compatibility control passed.")
    print(f"Shadow cases with all cards withheld: {withheld}/{pairs}.")
    print(f"Crossings blocked by command mismatch: {sum(map(int, blocked))} across {len(blocked)} jobs.")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seeds", default="1,2,3")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--paired", action="store_true")
    parser.add_argument("--shadow", action="store_true")
    args = parser.parse_args()
    seeds = [int(value) for value in args.seeds.split(",")]
    if not seeds or len(set(seeds)) != len(seeds) or not all(seed > 0 for seed in seeds):
        parser.error("Use a unique list of positive seed numbers.")
    results = Path(__file__).resolve().parents[1] / "results"
    reference = (results / "run-46451196096.md").read_text()
    compatibility = (results / "run-48139709901.md").read_text() if args.paired or args.shadow else None
    rows = list(shadow_exam(reference, seeds, compatibility) if args.shadow else exam(reference, seeds, args.paired, compatibility))
    if args.report:
        evaluate = score_shadow if args.shadow else score
        evaluate(args.report.read_text(), rows)
    else:
        print("# WTRACE lab exam: fixed weights, on/off controls, synthetic only.")
        print("|".join(",".join(row[-1]) for row in rows))


if __name__ == "__main__":
    main()
