"""Frozen synthetic comparison. No runtime alerts, dose changes or patient input."""
import argparse
from collections import Counter
from pathlib import Path
import re

from weight_context import matrix as context_matrix, verify
from weight_evidence import checked
from weight_trace_exam import replace

SEEDS = (263, 269, 271, 277, 281, 283, 293, 307, 311)
REPLICATION = (313, 317, 331, 337, 347, 349, 353, 359, 367)
DURATION = (373, 379, 383, 389, 397, 401, 409, 419, 421)
LIMIT = (431, 433, 439, 443, 449, 457, 461, 463, 467)
OUTCOMES = ("hit", "miss", "false", "clear")


def matrix(root, seeds=SEEDS):
    template = list(context_matrix(root))
    for seed in seeds:
        for kind, _, scenario, _, tokens in template:
            if kind == "shadow" and scenario in ("", "UNLOG_30"):
                yield ("reference" if not scenario else "negative", seed, scenario, "",
                       replace(tokens, f"SEED_{seed}"))
    yield template[-1]


def method(situation, all_trends=False):
    # Only the pre-decision stratum is used. Retain every original trend alert.
    # Suppress the extra IOB flag in the post-meal rising SMB-only stratum.
    if not re.fullmatch(r"(absorbing|postmeal|fasting)-(rise|fall|turn|flat)-(active|mixed|nonpositive)-(manual|smb|both|none)", situation):
        raise ValueError(f"Unknown situation {situation}")
    food, _, insulin, bolus = situation.split("-")
    if all_trends and (food, insulin, bolus) == ("postmeal", "active", "smb"):
        return "trend"
    if situation == "postmeal-rise-active-smb":
        return "trend"
    return "context"


def score_group(groups, all_trends=False, duration=False, limit=False):
    counts = Counter()
    for (key, situation), values in groups.items():
        choice = method(situation, all_trends)
        if duration:
            choice = "trend" if key == "DURA" and situation == "absorbing-fall-active-both" else "context"
        if limit:
            choice = "trend" if key == "MAX" else "context"
        if values["trend-hit"] > values["context-hit"] or values["trend-false"] > values["context-false"]:
            raise ValueError("Base trend alerts missing from the IOB method")
        for outcome in OUTCOMES:
            counts[outcome] += values[f"{choice}-{outcome}"]
    return counts


def evaluate(path, rows, all_trends=False, duration=False, limit=False):
    checked(path, rows)
    sections = re.split(r"^## Job ", path.read_text(), flags=re.M)[1:]
    by_job = {int(section.split()[0]): section for section in sections}
    results = []
    for i, (kind, seed, scenario, _, _) in enumerate(rows):
        if kind == "compatibility":
            if "AIMI audit WCONTEXT " in by_job[i]:
                raise ValueError("Context records on legacy control")
            continue
        totals, groups = verify(by_job[i])
        candidate = score_group(groups, all_trends, duration, limit)
        if sum(candidate.values()) != totals["complete"] or candidate["miss"] < totals["context-miss"]:
            raise ValueError("Changing denominators or inconsistent misses")
        results.append((seed, scenario, totals, candidate))
    return results


def report(results, all_trends=False, duration=False, limit=False):
    totals = Counter()
    candidate = Counter()
    improved = set()
    print("# Проверка дополнительных тревог AutoISF\n")
    if limit:
        print("Проверка окон, где только ограничение MAX повлияло на команду. В этих окнах "
              "сохраняются тревоги тренда. Во всех остальных сохранены оба сигнала.\n")
    elif duration:
        print("Проверка только для DURA при положительных COB, IOB и активности инсулина, "
              "падении глюкозы и наличии ручного болюса и SMB за предыдущие три часа. "
              "В этой группе учитываются тревоги тренда. Во всех остальных сохранены оба сигнала.\n")
    else:
        scope = "при любом направлении глюкозы" if all_trends else "при росте глюкозы"
        print(f"Проверка {scope} после еды при COB = 0, положительных IOB и активности инсулина "
              "и только SMB среди недавних болюсов. В этой группе новый вариант учитывает только "
              "тревоги тренда. Во всех остальных сохраняет оба сигнала.\n")
    print("В каждой строке пропуски и ложные тревоги показаны в порядке «тренд / с инсулином / новый вариант». "
          "Оцениваем первое снижение ниже 70 мг/дл в течение часа.\n")
    print("| Серия | Условия | Оценено | Прервано | Снижений | Пропуски | Ложные тревоги |")
    print("|---|---|---:|---:|---:|---|---|")
    for seed, scenario, base, trial in results:
        totals.update(base)
        candidate.update(trial)
        if trial["false"] < base["context-false"]:
            improved.add(seed)
        label = "Незаписанная еда" if scenario else "Исходные"
        low = base["trend-hit"] + base["trend-miss"]
        cells = [f"{base['trend-'+k]} / {base['context-'+k]} / {trial[k]}" for k in ("miss", "false")]
        print(f"| {seed} | {label} | {base['complete']} | {base['censored']} | {low} | {cells[0]} | {cells[1]} |")
    print("\n| Метод | Обнаружено | Пропущено | Ложные тревоги | Верно без тревоги |")
    print("|---|---:|---:|---:|---:|")
    for name, prefix, source in [("Тренд", "trend-", totals), ("С инсулином", "context-", totals),
                                 ("Новый вариант", "", candidate)]:
        print(f"| {name} | " + " | ".join(str(source[prefix + k]) for k in OUTCOMES) + " |")
    # Since the candidate only removes alarms, equal misses also rule out any
    # newly missed positive window. No trade of misses between strata is possible.
    passed = (candidate["miss"] == totals["context-miss"] and
              candidate["false"] < totals["context-false"] and candidate["hit"] > 0)
    print(f"\nКритерий уменьшения ложных тревог без дополнительных пропусков относительно варианта "
          f"с инсулином {'выполнен' if passed else 'не выполнен'}. "
          f"Сокращение ложных тревог наблюдалось в {len(improved)} из {len(SEEDS)} серий.")
    print(f"\nОценено {totals['complete']} из {totals['started']} окон. Окна пересекаются. "
          "Одна гипогликемия может учитываться несколько раз. Сценарии внутри серии связаны. "
          "Проверка относится к синтетическому прогнозу и не подтверждает безопасность изменения весов.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--report", type=Path)
    variant = parser.add_mutually_exclusive_group()
    variant.add_argument("--all-trends", action="store_true")
    variant.add_argument("--duration", action="store_true")
    variant.add_argument("--limit", action="store_true")
    args = parser.parse_args()
    seeds = SEEDS
    if args.duration:
        seeds = DURATION
    elif args.all_trends:
        seeds = REPLICATION
    elif args.limit:
        seeds = LIMIT
    rows = list(matrix(args.root, seeds))
    if args.report:
        report(evaluate(args.report, rows, args.all_trends, args.duration, args.limit), args.all_trends, args.duration, args.limit)
    else:
        print("# Frozen one-hour context comparison. Nine new seeds x two synthetic scenarios plus CTRL13A.")
        print("|".join(",".join(row[-1]) for row in rows))
