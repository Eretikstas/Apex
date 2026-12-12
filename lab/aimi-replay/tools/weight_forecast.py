"""Predeclared synthetic one-step outcome benchmark. No settings are written."""
import argparse
from decimal import Decimal
from pathlib import Path
from statistics import median

from weight_evidence import checked
from weight_trace_exam import SETTINGS, exam, replace

TRAIN = (223, 227, 229)
TEST = (233, 239, 241)
# Match WeightProbe in HistoryReplayTest. These are engineering test steps.
STEPS = dict(ACCE="0.01", BRAKE="0.02", PP="0.001", DURA="0.10",
             LOWER="0.02", HIGHER="0.02", MIN="0.05", MAX="0.05")
METRICS = ("Сенсор <70, п.п.", "Сенсор <54, п.п.", "Сенсор >180, п.п.",
           "Углеводы, г/день", "Модель <70, отсчёты", "Модель <54, отсчёты",
           "Модель >180, отсчёты", "Эпизоды <70", "Самая длинная серия <54, отсчёты",
           "Углеводы, г за период")


def matrix(root):
    reference = (root / "run-46451196096.md").read_text()
    compatibility = (root / "run-48139709901.md").read_text()
    if set(TRAIN) & set(TEST) or set(STEPS) != set(SETTINGS):
        raise ValueError("Invalid benchmark design")
    for kind, seed, key, _, tokens in exam(reference, TRAIN + TEST, True, compatibility):
        if kind in ("control", "compatibility"):
            yield kind, seed, "", "", tokens
        if kind == "reference":
            baseline = tokens + ["WSHADOW"]
            yield kind, seed, "", "", baseline
            for name, step in STEPS.items():
                pref, middle, *_ = SETTINGS[name]
                for sign, side in ((-1, "minus"), (1, "plus")):
                    value = Decimal(middle) + sign * Decimal(step)
                    yield "probe", seed, name, side, replace(baseline, f"{pref}_{value}")


def effects(rows, summaries, safety):
    refs = {seed: i for i, (kind, seed, *_) in enumerate(rows) if kind == "reference"}
    def metrics(i):
        sensor = tuple(summaries[i][j] for j in (0, 1, 2, 4))
        model = safety[i][1:]
        if len(sensor + model) != len(METRICS) or any(
                not x.is_finite() or x < 0 for x in sensor + model):
            raise ValueError(f"Invalid measurement in job {i}")
        return sensor + model
    changes = {}
    for i, (kind, seed, key, side, _) in enumerate(rows):
        if kind == "probe":
            before = metrics(refs[seed])
            changes[seed, key, side] = tuple(a - b for a, b in zip(metrics(i), before, strict=True))
    return changes


def forecast(training):
    # Median is the point estimate. Extrema only describe the training observations.
    columns = list(zip(*training, strict=True))
    return tuple((min(col), median(col), max(col)) for col in columns)


def classify(intervals):
    if any(low > 0 for low, _, _ in intervals):
        return "риск"
    if all(high <= 0 for _, _, high in intervals) and all(
            any(high < 0 for _, _, high in part) for part in (intervals[:4], intervals[4:])):
        return "улучшение"
    return "неясно"


def report(changes):
    print("# Прогноз на один лабораторный шаг AutoISF\n")
    print("Три последовательности для прогноза и три отдельные для проверки. "
          "Каждый вариант сравнивается с исходным на одинаковых внешних воздействиях. "
          "Знаки обозначают сторону тестового отклонения. Каждый отсчёт соответствует пяти минутам.\n")
    print("Риск фиксируется, если один и тот же показатель ухудшился во всех трёх обучающих прогонах. "
          "Улучшение требует отсутствия ухудшений и устойчивого выигрыша по сенсору и модели. "
          "Остальные прогнозы считаются неопределёнными.\n")
    print("| Параметр | Прогноз | Ухудшение хотя бы одной метрики из 10 | Рост времени <54 в модели |")
    print("|---|---|---:|---:|")
    errors = [[] for _ in METRICS]
    details = []
    for key in STEPS:
        for side in ("minus", "plus"):
            intervals = forecast([changes[s, key, side] for s in TRAIN])
            label = classify(intervals)
            observed = [changes[s, key, side] for s in TEST]
            name = key + (" −" if side == "minus" else " +")
            risks = sum(max(row) > 0 for row in observed)
            severe = sum(row[5] > 0 for row in observed)
            print(f"| {name} | {label} | {risks}/3 | {severe}/3 |")
            for j, (low, point, high) in enumerate(intervals):
                values = [row[j] for row in observed]
                errors[j].extend((point, low, high, value) for value in values)
                if j == 5:
                    details.append((name, low, point, high, values))
    print("\n## Проверка точности\n")
    print("Сравнение средней абсолютной ошибки медианного прогноза с прогнозом нулевого изменения. "
          "Последняя колонка показывает совпадение знака среди фактических ухудшений.\n")
    print("| Показатель | Ошибка прогноза | Ошибка нулевого прогноза | В пределах обучающих значений | Выявлено ухудшений |")
    print("|---|---:|---:|---:|---:|")
    for metric, cases in zip(METRICS, errors, strict=True):
        n = len(cases)
        error = sum(abs(p - v) for p, _, _, v in cases) / n
        baseline = sum(abs(v) for _, _, _, v in cases) / n
        covered = sum(low <= v <= high for _, low, high, v in cases)
        actual = sum(v > 0 for _, _, _, v in cases)
        detected = sum(p > 0 and v > 0 for p, _, _, v in cases)
        print(f"| {metric} | {error:.3f} | {baseline:.3f} | {covered}/{n} | {detected}/{actual} |")
    print("\n## Изменение времени ниже 54 мг/дл в модели, минуты\n")
    print("| Вариант | Минимум | Медиана | Максимум | Факт 233 | Факт 239 | Факт 241 |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for name, low, point, high, values in details:
        print(f"| {name} | " + " | ".join(str(5 * v) for v in (low, point, high, *values)) + " |")
    print("\nМинимум и максимум описывают три обучающие последовательности. "
          "Все параметры внутри последовательности используют общую исходную траекторию. "
          "Прогноз относится только к синтетической модели и не обосновывает изменение настроек пациента.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    rows = list(matrix(args.root))
    batch = [",".join(row[-1]) for row in rows]
    if len(batch) != 109 or len(set(batch)) != 109 or len("|".join(batch)) >= 65000:
        raise ValueError("Invalid synthetic matrix")
    if args.report:
        summaries, _, safety = checked(args.report, rows)
        report(effects(rows, summaries, safety))
    else:
        print("# Synthetic one-step forecast, training 223/227/229, holdout 233/239/241.")
        print("|".join(batch))


if __name__ == "__main__":
    main()
