"""Offline cross-checks for synthetic intervention pairs. No patient input or treatment output."""
import argparse
from collections import Counter, defaultdict
from math import isfinite, sqrt
from pathlib import Path
from statistics import mean

import episode_check as ep
import weight_forecast as wf
from weight_evidence import checked
from weight_trace_exam import SETTINGS, replace

DEVELOPMENT = wf.TRAIN + wf.TEST
FRESH = 521
ARMS = tuple((k, side) for k in SETTINGS for side in ("minus", "plus"))
CONTROLS = ("PROFX_0.8", "UNLOG_30")
PLAN = ("# Prospective paired identification 521. All eight settings both ways, unchanged weights "
        "under profile and food challenges, CTRL13A. No wrong attribution or control matches. "
        "Withhold on a single worse endpoint across any seed. No clinical advice.")


def matrix(root):
    for kind, seed, key, side, tokens in wf.matrix(root):
        if kind == "compatibility":
            yield kind, seed, key, side, tokens
        elif seed == DEVELOPMENT[0] and kind in ("reference", "probe"):
            arm = replace(tokens, f"SEED_{FRESH}")
            yield kind, FRESH, key, side, arm
            if kind == "reference":
                for case in CONTROLS:
                    yield "negative", FRESH, case, "", replace(arm, case)


def batch(root):
    return PLAN + "\n" + "|".join(",".join(row[-1]) for row in matrix(root)) + "\n"


def contrast(ref, trial):
    # No settings, seed, glycemic outcomes or intervention labels enter the features.
    # Square-root differences stabilize the influence of sparse cycle counts.
    if any(set(item) != set(SETTINGS) for item in (ref, trial)):
        raise ValueError("Incomplete paired features")
    return tuple(sqrt(trial[k][j]) - sqrt(ref[k][j]) for k in SETTINGS for j in (0, 1))


def features(rows, trace):
    refs = {seed: i for i, (kind, seed, *_) in enumerate(rows) if kind == "reference"}
    result = {}
    for i, (kind, seed, key, side, _) in enumerate(rows):
        if kind not in ("probe", "negative"):
            continue
        if (seed, (key, side)) in result:
            raise ValueError("Repeated challenge")
        result[seed, (key, side)] = contrast(trace[refs[seed]], trace[i])
    return result


def fit(data, seeds):
    # Nearest prototype with diagonal pooled within-class variance.
    # Unit regularizer suppresses apparently precise differences in tiny counts.
    centers = {}
    for label in ARMS:
        observations = [data[s, label] for s in seeds]
        centers[label] = tuple(mean(col) for col in zip(*observations, strict=True))
    variance = tuple(1 + mean((data[s, label][i]-centers[label][i])**2 for label in ARMS for s in seeds)
                     for i in range(2*len(SETTINGS)))
    def rank(x):
        if len(x) != len(variance) or any(not isfinite(a) for a in x):
            raise ValueError("Bad query")
        def score(y):
            return sum((a-b)**2/v for a, b, v in zip(x, y, variance, strict=True))
        scores = sorted((score(y), label) for label, y in centers.items())
        d, label = scores[0]
        if d >= min(score((0,)*len(x)), scores[1][0]):
            return None, d
        return label, d
    return rank


class Screen:
    def __init__(self, examples, negatives):
        if set(examples) != {(s, label) for s in DEVELOPMENT for label in ARMS}:
            raise ValueError("Unbalanced development matrix")
        if set(negatives) != {(s, (label, "")) for s in ep.FRESH for label in ("MEALX_1.6", "CHGISF_1.35")}:
            raise ValueError("Missing validation controls")
        self.models = []
        self.correct = defaultdict(list)
        self.wrong = Counter()
        for seed in DEVELOPMENT:
            model = fit(examples, [s for s in DEVELOPMENT if s != seed])
            self.models.append(model)
            for label in ARMS:
                guess, d = model(examples[seed, label])
                if guess == label:
                    self.correct[label].append(d)
                elif guess is not None:
                    self.wrong[guess] += 1
        self.nuisance = Counter()
        for x in negatives.values():
            # Even one fold with a spurious match bars this label.
            for guess in {model(x)[0] for model in self.models} - {None}:
                self.nuisance[guess] += 1

    def eligible(self, label):
        return len(self.correct[label]) >= 4 and not self.wrong[label] and not self.nuisance[label]

    def predict(self, x):
        answers = [model(x) for model in self.models]
        label = answers[0][0]
        if label is None or any(other != label for other, _ in answers) or not self.eligible(label):
            return None
        return label if max(d for _, d in answers) <= max(self.correct[label]) else None


def outcomes(values):
    if len(values) != len(wf.METRICS) or any(not isfinite(v) for v in values):
        raise ValueError("Invalid pair outcome")
    if any(v > 0 for v in values):
        return "worse"
    if min(values[:4]) < 0 and min(values[4:]) < 0:
        return "supported"
    return "inconclusive"


def keyed_effects(rows, sensor, body):
    # The forecast module indexes by three fields. Use the same nested arm key as features().
    return {(seed, (key, side)): values
            for (seed, key, side), values in wf.effects(rows, sensor, body).items()}


def prepare(root, bank, controls):
    rows = list(wf.matrix(root))
    sensor, trace, body = checked(bank, rows)
    checks = list(ep.matrix(root))
    _, nuisance, _ = checked(controls, checks)
    screen = Screen(features(rows, trace), features(checks, nuisance))
    return screen, keyed_effects(rows, sensor, body)


def assessment(label, changes, screen, predictions):
    # This is a gate for further laboratory work. No clinical transition exists.
    if label not in ARMS:
        raise ValueError("Invalid arm")
    expected = {(seed, arm) for seed in (*DEVELOPMENT, FRESH) for arm in ARMS}
    if set(changes) != expected or set(predictions) != set(ARMS) | {(x, "") for x in CONTROLS}:
        raise ValueError("Missing or repeated scenarios")
    decisions = Counter(outcomes(changes[s, label]) for s in (*DEVELOPMENT, FRESH))
    flags = []
    if decisions["worse"]:
        flags.append("ухудшение")
    if decisions["inconclusive"]:
        flags.append("нет устойчивого улучшения")
    if not screen.eligible(label):
        flags.append("неустойчивое распознавание")
    if any(predictions[c, ""] is not None for c in CONTROLS):
        flags.append("срабатывание на контроле")
    if any(v is not None and v != k for k, v in predictions.items() if k in ARMS):
        flags.append("ошибка распознавания в серии")
    if predictions[label] != label:
        flags.append("нет подтверждения")
    return decisions, flags


def evaluate(root, bank, controls, fresh):
    screen, changes = prepare(root, bank, controls)
    rows = list(matrix(root))
    sensor, trace, body = checked(fresh, rows)
    # Predict with cycle counters alone. Labels only index the answer key.
    queries = features(rows, trace)
    predictions = {label: screen.predict(x) for (_, label), x in queries.items()}
    changes.update(keyed_effects(rows, sensor, body))
    if len(queries) != len(ARMS) + len(CONTROLS):
        raise ValueError("Incomplete blind challenge")
    return screen, changes, predictions, {label: x for (_, label), x in queries.items()}


def display(label):
    if label is None:
        return "отказ"
    key, side = label
    return key + ({"plus": " +", "minus": " −", "": ""}[side])


def explain(screen, queries):
    # Descriptive only. Exposure of the votes does not change the frozen decision.
    print("\n## Дополнительный разбор до применения защиты\n")
    print("После завершения проверки отдельно выведены совпадения всех шести моделей. "
          "Они используют пересекающиеся наборы данных. Даже единогласие не является "
          "независимым подтверждением причины. В таблице приведены все единогласные "
          "ненулевые совпадения.\n")
    print("| Условие | Первый выбор всех моделей | Верно в разработке из 6 | Ложных совпадений на других пробах | Ложных совпадений на 12 контролях | Итог |")
    print("|---|---|---:|---:|---:|---|")
    names = {"PROFX_0.8": "Изменён базальный профиль", "UNLOG_30": "Незаписанная еда"}
    for label, x in queries.items():
        choices = {model(x)[0] for model in screen.models}
        if len(choices) != 1 or None in choices:
            continue
        first = choices.pop()
        print(f"| {names.get(label[0], display(label))} | {display(first)} | {len(screen.correct[first])} | "
              f"{screen.wrong[first]} | {screen.nuisance[first]} | {display(screen.predict(x))} |")


def report(screen, changes, predictions, queries=None):
    wrong = sum(predictions[k] not in (None, k) for k in ARMS)
    right = sum(predictions[k] == k for k in ARMS)
    controls = sum(predictions[c, ""] is not None for c in CONTROLS)
    print("# Ученик AutoISF — проверка одного изменения за раз\n")
    print("Только искусственные данные. Знаки в таблицах обозначают, какое отклонение было введено "
          "при тестировании. Программа не выводит новые настройки и не управляет подачей инсулина.\n")
    print("## Независимая проверка распознавания\n")
    print(f"При 16 изменениях распознано верно — {right}, ошибочно — {wrong}, отказов — {16-right-wrong}. "
          f"Ложных срабатываний в двух контрольных случаях — {controls}. "
          "Отказ не считается правильным распознаванием.\n")
    print("| Введённое изменение | Верно в разработке из 6 | Ложных совпадений на других параметрах | Ложных совпадений на 12 контролях | Ответ на новой серии |")
    print("|---|---:|---:|---:|---|")
    for label in ARMS:
        print(f"| {display(label)} | {len(screen.correct[label])} | {screen.wrong[label]} | "
              f"{screen.nuisance[label]} | {display(predictions[label])} |")
    for case, name in zip(CONTROLS, ("Сдвиг базального профиля", "Незаписанная еда"), strict=True):
        print(f"| {name} | — | — | — | {display(predictions[case, ''])} |")
    if queries is not None:
        explain(screen, queries)
    print("\n## Отдельная проверка исходов\n")
    print("В каждой паре одна и та же последовательность воздействий. Изменён ровно один параметр. "
          "Проверяются доли времени по сенсору ниже 70, ниже 54 и выше 180 мг/дл, углеводы для "
          "купирования снижений, а также соответствующие отсчёты и углеводы в модели, число эпизодов "
          "ниже 70 и самая длинная серия ниже 54. Одного ухудшения в любом сравнении достаточно "
          "для отказа. Для положительного результата должно быть строгое улучшение хотя бы по одному "
          "показателю сенсора или помощи и одному показателю модели без ухудшений.\n")
    print("| Тест | Улучшение из 7 | Ухудшение из 7 | Рост времени модели ниже 54 из 7 | Решение по дальнейшей проверке |")
    print("|---|---:|---:|---:|---|")
    candidates = 0
    for label in ARMS:
        counts, flags = assessment(label, changes, screen, predictions)
        severe = sum(changes[seed, label][5] > 0 for seed in (*DEVELOPMENT, FRESH))
        candidates += int(not flags)
        verdict = "Отказ — " + ", ".join(flags) if flags else "Нужна новая лабораторная проверка"
        print(f"| {display(label)} | {counts['supported']} | {counts['worse']} | {severe} | {verdict} |")
    print(f"\nК дальнейшей проверке прошло {candidates} из 16 вариантов. "
          "Даже положительный результат не разрешает изменение терапии.\n")
    print("## Как работала проверка\n")
    print("1. По [109 заданиям](run-48986654689.md) взяты шесть исходных траекторий и 96 сравниваемых "
          "с ними вариантов. На вход подаются разности квадратных корней из числа циклов с изменением "
          "чувствительности и команды по каждому из восьми параметров. Значения настроек и исходы "
          "распознавателю недоступны. Ему необходима парная исходная траектория.")
    print("2. Шесть раз исключали одну последовательность целиком. Сравнивали с ближайшим средним "
          "примером по 16 признакам с поправкой на внутригрупповую дисперсию. Нулевое изменение или "
          "одинаковое расстояние до двух ближайших вариантов даёт отказ, если ближайший вариант "
          "не выигрывает однозначно.")
    print("3. Для продолжения требовались совпадения хотя бы на четырёх из шести последовательностей, "
          "отсутствие ошибочных совпадений с другими изменениями и на [12 контролях еды и чувствительности]"
          "(run-49075016843.md). При проверке новой пары все шесть моделей должны выбрать один вариант "
          "в пределах наибольшего расстояния ранее верных совпадений.")
    print("4. В новой последовательности 521 проверили все 16 отклонений и два случая, когда веса "
          "не менялись. Ошибка в распознавании либо ложный вывод на контрольном примере блокирует "
          "всю серию. Проверены контроль совместимости, входы, синхронность воздействий и все шаги.")
    print("\nПри формировании отчёта после запуска исправлено несовпадение форматов ключей "
          "таблицы исходов и проверяющего кода. Выбор параметра, правила отказа и пороги не менялись.")
    print("\nПравила подобраны на старых сериях. Независимая серия только одна. "
          "Числа совпадений не являются вероятностью безопасности. Причину конкретного снижения "
          "глюкозы по этим агрегатам установить нельзя.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--reports", type=Path, nargs=3)
    args = parser.parse_args()
    if args.reports:
        report(*evaluate(args.root, *args.reports))
    else:
        print(batch(args.root), end="")
