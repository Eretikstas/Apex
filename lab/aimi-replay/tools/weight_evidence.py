"""Offline screen for synthetic WTRACE exams. Never proposes a dosing change."""
import argparse
from collections import Counter
from contextlib import redirect_stdout
from io import StringIO
from math import log
from pathlib import Path
import re

from weight_trace_exam import SETTINGS, exam, read_report, score, score_shadow, shadow_exam


def signature(counters):
    # The classifier sees only command and ISF counts. No labels, preferences or outcomes.
    totals = [sum(row[channel] for row in counters.values()) for channel in (0, 1)]
    if not all(totals):
        return None
    return tuple(log((counters[key][channel] + 1) / (totals[channel] + len(SETTINGS)))
                 for key in SETTINGS for channel in (0, 1))


def distance(left, right):
    return sum(abs(a - b) for a, b in zip(left, right, strict=True))


def identify(query, library):
    if query is None or len(library) < 2:
        return None
    # Require consensus across independent seeds and separation from every rival,
    # including both directions, the reference and all confounder examples.
    matches = []
    for examples in library:
        if any(vector is None for vector in examples.values()):
            return None
        ranked = sorted((distance(query, vector), label) for label, vector in examples.items())
        matches.append(ranked)
    winner = matches[0][0][1]
    if winner[0] != "planted" or any(row[0][1] != winner for row in matches):
        return None
    farthest = max(row[0][0] for row in matches)
    closest_rival = min(row[1][0] for row in matches)
    exemplars = [examples[winner] for examples in library]
    spread = max(distance(a, b) for a in exemplars for b in exemplars)
    separation = min(distance(a, b) for a in exemplars for examples in library
                     for label, b in examples.items() if label != winner)
    if max(farthest, spread) >= min(closest_rival, separation):
        return None
    return winner


def checked(path, rows, shadow=False):
    report = path.read_text()
    with redirect_stdout(StringIO()):
        (score_shadow if shadow else score)(report, rows)
    summaries, diagnostics, _, _, _, safety, _ = read_report(report)
    # Reject duplicate or malformed data that the aggregate parser could overwrite.
    headings = re.findall(r"^## Job (\d+)\b", report, re.M)
    if sorted(map(int, headings)) != list(range(len(rows))):
        raise ValueError("Missing or repeated jobs")
    for section in re.split(r"^## Job ", report, flags=re.M)[1:]:
        index = int(section.split()[0])
        if index not in diagnostics:
            continue
        keys = re.findall(r"^AIMI audit WTRACE (\w+): isfCycles=", section, re.M)
        if sorted(keys) != sorted(SETTINGS):
            raise ValueError(f"Invalid parameter audit in job {index}")
        if any(not 0 <= decision <= isf <= 16128 for isf, decision, _ in diagnostics[index].values()):
            raise ValueError(f"Impossible counts in job {index}")
    return summaries, diagnostics, safety


def examples(rows, diagnostics):
    groups = {}
    for i, (kind, seed, setting, direction, _) in enumerate(rows):
        if kind in ("reference", "planted", "negative"):
            groups.setdefault(seed, {})[kind, setting, direction] = signature(diagnostics[i])
    return groups


def restoration(before, restored, body_before, body_restored):
    sensor = [0, 1, 2, 4]
    deltas = [restored[i] - before[i] for i in sensor]
    body = [a - b for a, b in zip(body_restored[1:], body_before[1:], strict=True)]
    return max(deltas + body) <= 0 and min(deltas) < 0 and min(body) < 0


def evaluate(groups, training):
    results = Counter()
    predictions = {}
    for seed, cases in groups.items():
        library = [examples for other, examples in training.items() if other != seed]
        for label, vector in cases.items():
            prediction = identify(vector, library)
            predictions[seed, label] = prediction
            if label[0] == "planted":
                result = "miss" if prediction is None else "hit" if prediction == label else "wrong"
                results[label[1], result] += 1
            else:
                results["control", "false" if prediction else "silent"] += 1
    return results, predictions


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path, help="Directory containing the published synthetic exam reports")
    args = parser.parse_args()
    root = args.results
    source = (root / "run-46451196096.md").read_text()
    compatibility = (root / "run-48139709901.md").read_text()
    rows = list(exam(source, [41, 73, 109], True, compatibility))
    summaries, diagnostics, safety = checked(root / "run-48956313077.md", rows)
    training = examples(rows, diagnostics)
    development, predictions = evaluate(training, training)
    older = list(exam(source, [1, 2, 3]))
    _, previous, _ = checked(root / "run-48952708500.md", older)
    transfer, _ = evaluate(examples(older, previous), training)
    references = {seed: i for i, (kind, seed, *_) in enumerate(rows) if kind == "reference"}
    qualified = []
    for i, (kind, seed, setting, direction, _) in enumerate(rows):
        if kind != "planted":
            continue
        ref = references[seed]
        if restoration(summaries[i], summaries[ref], safety[i], safety[ref]):
            label = kind, setting, direction
            qualified.append((seed, setting, predictions[seed, label] == label))

    print("# Проверка «Ученика» на синтетических данных\n")
    print("Поиск изменённой настройки по счётчикам ISF и команд. Значения настроек и исходы скрыты при распознавании.")
    print("В каждой ячейке указаны верные ответы, ошибки и отказы. Верный ответ требует совпадения параметра и стороны отклонения.")
    print("В основной серии каждый раз исключали из обучения всю проверяемую последовательность. В ранней серии использована предыдущая версия симулятора.\n")
    print("| Параметр | Основная серия | Ранняя серия |")
    print("|---|---|---|")
    for key in SETTINGS:
        cells = [" / ".join(str(result[key, state]) for state in ("hit", "wrong", "miss"))
                 for result in (development, transfer)]
        print(f"| {key} | {cells[0]} | {cells[1]} |")
    for name, result in (("Основная серия", development), ("Ранняя серия", transfer)):
        false = result["control", "false"]
        total = false + result["control", "silent"]
        print(f"\n{name} — ложные совпадения в контрольных случаях {false} из {total}.")
    print("\n## Проверка исходов\n")
    print("Восстановление исходной настройки улучшало показатели сенсора и модели без ухудшения проверяемых показателей в следующих случаях.\n")
    for seed, setting, correct in qualified:
        status = "распознано" if correct else "не подтверждено"
        print(f"- {setting}, последовательность {seed} — {status}.")
    print(f"\nВсего таких случаев {len(qualified)} из 48. Для остальных влияние на исход остаётся неопределённым.")
    print("Эти два этапа оценивают разные свойства. Распознавание искусственного изменения само по себе не доказывает причину гипогликемии.")
    print("\n## Сверка команд по правилам Apex\n")
    pairs = list(shadow_exam(source, [73, 127], compatibility))
    _, trace, _ = checked(root / "run-48979587957.md", pairs, shadow=True)
    print("Число циклов, в которых проба меняла команду, по десяти парам. При расхождении любой пробы исключается весь цикл.\n")
    print("| Параметр | До сверки | После сверки |")
    print("|---|---:|---:|")
    for key in SETTINGS:
        counts = [sum(trace[i][key][1] for i, row in enumerate(pairs) if row[0] == kind)
                  for kind in ("original", "shadow")]
        print(f"| {key} | {counts[0]} | {counts[1]} |")
    compare_pairs(pairs, trace, training, "Проверка на двух последовательностях")
    confirm = root / "run-confirm.md"
    if confirm.exists():
        holdout = [row for row in shadow_exam(source, [151, 173, 197], compatibility)
                   if row[2] in ("", "PP", "MAX")]
        _, counts, _ = checked(confirm, holdout, shadow=True)
        compare_pairs(holdout, counts, training, "Новые последовательности")
    print("\nСерии содержат повторные наблюдения одних и тех же сценариев. Выбор метода учитывал основную серию. "
          "Применимость к данным пациента и безопасность изменения настроек не установлены.")


def compare_pairs(rows, trace, training, title):
    print(f"\n## {title}\n")
    print("Кандидат проходит сверку, только когда оба расчёта независимо указывают на один параметр и сторону отклонения. "
          "Несовпадение блокирует вывод.\n")
    print("| Последовательность | Проверка | Исходный расчёт | Сверка | Совпадение с заданием |")
    print("|---|---|---|---|---|")
    names = {"": "Контроль", "UNLOG_30": "Пропущенная еда", "COMPRESS_2": "Сдавление сенсора"}
    for i, (kind, seed, setting, direction, _) in enumerate(rows):
        if kind != "shadow":
            continue
        library = [cases for other, cases in training.items() if seed != other]
        original, shadow = [identify(signature(trace[j]), library) for j in (i - 1, i)]
        candidate = original if original == shadow else None
        if candidate is None:
            result = "отказ" if direction else "контроль пройден"
        else:
            result = "да" if candidate == ("planted", setting, direction) else "ошибка"
        first = original[1] if original else "—"
        second = shadow[1] if shadow else "—"
        print(f"| {seed} | {names.get(setting, setting)} | {first} | {second} | {result} |")


if __name__ == "__main__":
    main()
