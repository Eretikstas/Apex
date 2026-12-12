"""Generate and verify paired synthetic decision-context reports."""
from collections import Counter
from pathlib import Path
import argparse
import re

from weight_trace_exam import SETTINGS, exam, replace
from weight_evidence import checked


def matrix(root):
    reference = (root / "run-46451196096.md").read_text()
    control = (root / "run-48139709901.md").read_text()
    scenarios = ["", "ACT_10", "ILL_30", "UNLOG_30", "COMPRESS_3", "NOISE_0.12"]
    for kind, seed, _, _, tokens in exam(reference, [251], True, control):
        if kind == "compatibility":
            yield kind, seed, "", "", tokens
        if kind == "reference":
            for scenario in scenarios:
                base = (replace(tokens, scenario) if scenario else tokens) + ["WSHADOW"]
                yield "original", seed, scenario, "", base
                yield "shadow", seed, scenario, "", base + ["WCONTEXT"]


def counters(line):
    result = Counter()
    for item in line.split():
        name, value = item.split("=")
        if name in result or not value.isdigit():
            raise ValueError(f"Invalid counter {item}")
        result[name] = int(value)
    return result


def verify(section):
    lines = re.findall(r"^AIMI audit WCONTEXT (.+)$", section, re.M)
    if not lines or not lines[0].startswith("totals "):
        raise ValueError("Missing context summary")
    total = counters(lines[0].split(" ", 1)[1])
    grouped = Counter()
    contexts = {}
    for line in lines[1:]:
        key, situation, values = line.split(" ", 2)
        if key not in SETTINGS or (key, situation) in contexts:
            raise ValueError("Unexpected or duplicate context")
        counts = counters(values)
        contexts[key, situation] = counts
        for method in ("trend", "context"):
            if sum(counts[f"{method}-{k}"] for k in ("hit", "miss", "false", "clear")) != counts["complete"]:
                raise ValueError("Unreconciled predictions")
            if counts[f"{method}-hit"] + counts[f"{method}-miss"] != counts["low"]:
                raise ValueError("Unreconciled outcomes")
        grouped.update(counts)
    if total["seen"] != 16128 or total["seen"] != total["started"] + sum(
            v for k, v in total.items() if k.startswith("skip-")):
        raise ValueError("Unreconciled cycles")
    if total["started"] != total["censored"] + total["complete"] or total["censored"] != sum(
            v for k, v in total.items() if k.startswith("stop-")):
        raise ValueError("Unreconciled follow-up")
    if any(total[k] != grouped[k] for k in set(total) | set(grouped)
           if k in ("complete", "censored") or k.startswith(("trend-", "context-"))):
        raise ValueError("Inconsistent totals")
    return total, contexts


def breakdown(contexts):
    dimensions = (
        {"fasting": "Вне еды", "postmeal": "После еды, COB = 0", "absorbing": "Есть остаточные углеводы"},
        {"rise": "Рост", "fall": "Падение", "turn": "Смена направления", "flat": "Ровный тренд"},
        {"active": "Положительные IOB и активность инсулина", "mixed": "Разные знаки IOB и активности",
         "nonpositive": "IOB и активность неположительны"},
        {"none": "Без недавнего болюса", "smb": "Только SMB", "manual": "Ручной болюс", "both": "Болюс и SMB"},
    )
    print("\n## Условия в момент решения, исходный сценарий\n")
    print("Каждое окно входит в четыре группы по еде, тренду, инсулину и истории болюсов. "
          "Суммировать группы между собой нельзя.\n")
    print("| Условия | Оценено | Прервано | Снижений | Пропуски тренд / с инсулином | Ложные тревоги тренд / с инсулином |")
    print("|---|---:|---:|---:|---:|---:|")
    for index, dimension in enumerate(dimensions):
        for label, name in dimension.items():
            values = Counter()
            for (_, situation), counts in contexts.items():
                if situation.split("-")[index] == label:
                    values.update(counts)
            print(f"| {name} | {values['complete']} | {values['censored']} | {values['low']} | "
                  f"{values['trend-miss']} / {values['context-miss']} | {values['trend-false']} / {values['context-false']} |")


def evaluate(path, rows):
    _, trace, _ = checked(path, rows, shadow=True)
    sections = re.split(r"^## Job ", path.read_text(), flags=re.M)[1:]
    by_job = {int(s.split()[0]): s for s in sections}
    results = {}
    for i, (kind, _, scenario, _, _) in enumerate(rows):
        if kind != "shadow":
            if "AIMI audit WCONTEXT " in by_job[i]:
                raise ValueError("Context enabled in control")
            continue
        if trace[i] != trace[i - 1]:
            raise ValueError("Context changed the weight trace")
        results[scenario] = verify(by_job[i])
    names = {"": "Исходный", "ACT_10": "Физическая активность", "ILL_30": "Болезнь",
             "UNLOG_30": "Незаписанная еда", "COMPRESS_3": "Сдавление сенсора", "NOISE_0.12": "Колебания модели"}
    reasons_ru = {"shadow-command-mismatch": "расхождение команд при сверке",
                  "unexplained-rise": "необъяснённый рост", "meal-entry": "еда или болюс",
                  "sensor": "сомнительные данные сенсора"}
    overall = Counter()
    for totals, _ in results.values():
        overall.update(totals)
    print("# Ситуационный анализ AutoISF\n")
    print(f"Из {overall['started']} окон удалось оценить {overall['complete']}. "
          f"Снижение зарегистрировано в {overall['trend-hit'] + overall['trend-miss']} окнах. "
          f"При учёте инсулина число пропусков изменилось с {overall['trend-miss']} до {overall['context-miss']}, "
          f"ложных тревог — с {overall['trend-false']} до {overall['context-false']}.\n")
    print("Окна начинаются при изменении команды ровно одним параметром. "
          "Исход — первое снижение ниже 70 мг/дл в ближайший час. Прерванные окна исключены из оценки. "
          "Окна пересекаются и могут относиться к одному снижению.\n")
    print("| Сценарий | Начато | Прервано | Оценено | Снижений | Пропуски тренд / с инсулином | Ложные тревоги тренд / с инсулином |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for scenario, (t, _) in results.items():
        low = t["trend-hit"] + t["trend-miss"]
        print(f"| {names[scenario]} | {t['started']} | {t['censored']} | {t['complete']} | {low} | "
              f"{t['trend-miss']} / {t['context-miss']} | {t['trend-false']} / {t['context-false']} |")
    print("\n## Исходный сценарий по параметрам\n")
    print("| Параметр | Оценено | Прервано | Снижений | Пропуски с инсулином | Ложные тревоги с инсулином |")
    print("|---|---:|---:|---:|---:|---:|")
    for key in SETTINGS:
        counts = Counter()
        for (setting, _), values in results[""][1].items():
            if key == setting:
                counts.update(values)
        print(f"| {key} | {counts['complete']} | {counts['censored']} | {counts['low']} | "
              f"{counts['context-miss']} | {counts['context-false']} |")
    breakdown(results[""][1])
    print("\n## Причины прерывания наблюдения\n")
    print("Для каждого сценария указаны три самые частые причины. Если возникло несколько причин одновременно, "
          "счётчик учитывает первую сработавшую проверку.\n")
    for scenario, (totals, _) in results.items():
        stops = Counter({k[5:]: v for k, v in totals.items() if k.startswith("stop-")})
        reasons = ", ".join(f"{reasons_ru.get(k, k)} ({v})" for k, v in stops.most_common(3))
        print(f"- {names[scenario]} — {reasons or 'нет прерываний'}")
    print("\nБазовый прогноз продолжает краткосрочный тренд на час. Второй дополнительно учитывает "
          "активный инсулин и его текущую активность. Еда, COB и история болюсов используются для "
          "группировки и отбора окон. Активность и болезнь задаются симулятором. В последнем сценарии "
          "повышена вариабельность модели глюкозы. Шум измерений сенсора задаётся отдельно.")
    print("\nОдна синтетическая последовательность с разными помехами. Влияние параметра на команду "
          "не устанавливает причину последующего снижения. Результат не предназначен для выбора дозы.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    rows = list(matrix(args.root))
    if args.report:
        evaluate(args.report, rows)
    else:
        print("# Paired WCONTEXT audit, five synthetic challenges plus reference and CTRL13A")
        print("|".join(",".join(row[-1]) for row in rows))
