"""Exploratory whole-sequence sensitivity check after the frozen forecast exam."""
from itertools import combinations
from statistics import median
from pathlib import Path
import argparse

from weight_forecast import TRAIN, TEST, STEPS, checked, effects, matrix


def evaluate(changes, baseline, train, test):
    rows = []
    for key in STEPS:
        for side in ("minus", "plus"):
            delta = median(changes[s, key, side][5] for s in train)
            level = median(baseline[s] + changes[s, key, side][5] for s in train)
            for seed in test:
                observed = changes[seed, key, side][5]
                rows.append((observed, 0, delta, level - baseline[seed]))
    return rows


def summary(rows, column):
    error = sum(abs(row[column] - row[0]) for row in rows) * 5 / len(rows)
    misses = sum(row[0] > 0 and row[column] <= 0 for row in rows)
    false = sum(row[0] <= 0 and row[column] > 0 for row in rows)
    return error, misses, false


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    design = list(matrix(args.root))
    sensor, _, body = checked(args.report, design)
    baseline = {seed: body[i][2] for i, (kind, seed, *_) in enumerate(design) if kind == "reference"}
    changes = effects(design, sensor, body)
    print("## Дополнительный разбор после первого теста\n")
    print("Исходное время ниже 54 мг/дл и число ухудшений в модели за 28 дней. "
          "Каждая последовательность содержит 16 вариантов с общей исходной траекторией.\n")
    print("| Серия | Назначение | Исходно, минут | Рост времени |")
    print("|---|---|---:|---:|")
    for seed, count in baseline.items():
        worse = sum(v[5] > 0 for (s, _, _), v in changes.items() if s == seed)
        print(f"| {seed} | {'обучение' if seed in TRAIN else 'проверка'} | {count * 5} | {worse}/16 |")
    print("\nПервый метод прогнозирует изменение по медиане парных разностей. "
          "Дополнительный метод прогнозирует итоговое время по медиане итогов для данного варианта "
          "и вычитает известное исходное время проверяемой серии. Он выбран после просмотра результатов.\n")
    print("| Метод | Ошибка, мин | Пропуски из 29 | Ложные тревоги из 19 |")
    print("|---|---:|---:|---:|")
    primary = evaluate(changes, baseline, TRAIN, TEST)
    names = ("Без сдвига", "Медиана изменений", "Медиана итогов")
    for column, name in enumerate(names, 1):
        error, misses, false = summary(primary, column)
        print(f"| {name} | {error:.1f} | {misses} | {false} |")
    sequences = TRAIN + TEST
    splits = [evaluate(changes, baseline, train, [s for s in sequences if s not in train])
              for train in combinations(sequences, 3)]
    print("\n### Устойчивость на всех 20 разбиениях по три серии\n")
    print("Разбиения повторно используют те же шесть серий. Результаты зависимы. "
          "Колонка выигрышей учитывает только строго меньшую ошибку относительно прогноза без сдвига.\n")
    print("| Метод | Медиана ошибки, мин | Диапазон ошибки, мин | Выигрыши |")
    print("|---|---:|---:|---:|")
    for column, name in enumerate(names, 1):
        errors = [summary(rows, column)[0] for rows in splits]
        wins = sum(error < summary(rows, 1)[0] for rows, error in zip(splits, errors, strict=True))
        print(f"| {name} | {median(errors):.1f} | {min(errors):.1f}–{max(errors):.1f} | {wins}/20 |")


if __name__ == "__main__":
    main()
