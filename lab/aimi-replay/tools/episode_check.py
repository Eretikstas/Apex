"""Offline synthetic WEVENT replication and stress test. Never changes alerts."""
from collections import Counter
from pathlib import Path
import re
from context_confirmation import matrix as baseline
from weight_context import counters, verify
from weight_evidence import checked
from weight_trace_exam import SETTINGS, replace

FRESH = (479, 487, 491, 499, 503, 509)
PLAN = ("# WEVENT: 379 on/off replication excluded. Six fresh seeds x reference, larger meals, "
        "increased sensitivity. Reject MAX filter on any lost event or low window. "
        "Require fewer false windows and detected MAX-only events on at least two fresh seeds, else hold.")


def matrix(root):
    rows = list(baseline(root, (379, *FRESH)))
    for kind, seed, scenario, direction, tokens in rows:
        if kind == "compatibility":
            yield kind, seed, scenario, direction, tokens
        elif not scenario:
            yield kind, seed, scenario, direction, tokens + ["WEVENT"]
            if seed == 379:
                yield "control", seed, "", "", tokens
            else:
                for change in ("MEALX_1.6", "CHGISF_1.35"):
                    yield "negative", seed, change, "", replace(tokens, change) + ["WEVENT"]


def batch(root):
    return PLAN + "\n" + "|".join(",".join(r[-1]) for r in matrix(root)) + "\n"


KEYS = (*SETTINGS, "mixed")
FIELDS = ("count", "trend", "context", "filter")


def events(section, by_setting):
    lines = [line for line in section.splitlines() if line.startswith("AIMI audit WEVENT")]
    prefix = "AIMI audit WEVENT v1 "
    if len(lines) != 1 or not lines[0].startswith(prefix):
        raise ValueError("Missing or repeated event summary")
    e = counters(lines[0][len(prefix):])
    valid = {"total", "uncovered"} | {f"{k}-{field}" for k in KEYS for field in FIELDS}
    if set(e) - valid or "total" not in e or e["total"] > 16128 // 4:
        raise ValueError("Unknown or invalid event counters")
    if e["total"] != e["uncovered"] + sum(e[k+"-count"] for k in KEYS):
        raise ValueError("Event totals disagree")
    for k in KEYS:
        n, trend, context, trial = (e[f"{k}-{field}"] for field in FIELDS)
        if not 0 <= trend <= trial <= context <= n:
            raise ValueError("Impossible alert nesting")
        if k == "mixed":
            continue
        if trial != (trend if k == "MAX" else context):
            raise ValueError("Unexpected filter outside MAX")
        w = by_setting[k]
        if (n > w["low"] or context > w["context-hit"] or trend > w["trend-hit"]
                or n-context > w["context-miss"] or n-trend > w["trend-miss"]):
            raise ValueError("More episodes than supporting windows")
    if sum(e[k+"-count"] * (2 if k == "mixed" else 1) for k in KEYS) > sum(
            w["low"] for w in by_setting.values()):
        raise ValueError("Mixed events without supporting windows")
    return e


def audit(root, path):
    rows = list(matrix(root))
    summaries, diagnostics, safety = checked(path, rows)
    sections = {int(s.split()[0]): s for s in re.split("^## Job ", path.read_text(), flags=re.M)[1:]}
    if any(v[0] != v[1] for v in (summaries, diagnostics, safety)) or verify(sections[0]) != verify(sections[1]):
        raise ValueError("On/off control mismatch")
    results = []
    for i, (_, seed, scenario, _, tokens) in enumerate(rows):
        section = sections[i]
        if "WEVENT" not in tokens:
            if "AIMI audit WEVENT" in section:
                raise ValueError("Event report on legacy control")
            continue
        totals, groups = verify(section)
        by_setting = {k: Counter() for k in SETTINGS}
        for (k, _), v in groups.items():
            if v["context-hit"] < v["trend-hit"] or v["context-false"] < v["trend-false"]:
                raise ValueError("Missing trend alerts")
            by_setting[k].update(v)
        e = events(section, by_setting)
        if seed == 379 and by_setting["MAX"]["context-miss"] != 1:
            raise ValueError("Known MAX miss did not reproduce")
        results.append((seed, scenario or "База", e, by_setting, totals))
    return results


def decide(results):
    detected = set()
    saved = lost = lost_events = 0
    for seed, _, e, w, _ in results:
        if seed not in FRESH:
            continue
        if e["MAX-filter"]:
            detected.add(seed)
        saved += w["MAX"]["context-false"] - w["MAX"]["trend-false"]
        lost += w["MAX"]["context-hit"] - w["MAX"]["trend-hit"]
        lost_events += sum(e[k+"-context"] - e[k+"-filter"] for k in KEYS)
    status = "REJECT" if lost or lost_events else "SCREEN" if len(detected) >= 2 and saved else "HOLD"
    return status, saved, lost, lost_events, len(detected)


def report(results):
    status, saved, lost, lost_events, seeds = decide(results)
    fresh = [row for row in results if row[0] in FRESH]
    if len(fresh) != 18 or len(results) != 19:
        raise ValueError("Incomplete stress batch")
    aggregate = Counter()
    windows = {key: Counter() for key in SETTINGS}
    totals = Counter()
    for _, _, e, w, t in fresh:
        aggregate.update(e)
        totals.update(t)
        for key in SETTINGS:
            windows[key].update(w[key])
    verdict = {"HOLD": "Доказательств недостаточно", "REJECT": "Фильтр отклонён",
               "SCREEN": "Выполнен предварительный критерий симуляции"}[status]
    print("# Ученик AutoISF — проверка MAX по отдельным эпизодам\n")
    print(f"**{verdict}.** Сокращение числа ложных сигналов в окнах — {saved}. "
          f"Дополнительно пропущено окон со снижением — {lost}, отдельных эпизодов — {lost_events}. "
          f"Обнаружения в группе MAX после фильтра были на {seeds} из 6 последовательностей.\n")
    print("Только симуляция. Фильтр оставляет сигнал тренда в окнах MAX, а в остальных учитывает "
          "также активный инсулин. По заранее заданному критерию любой новый пропуск исключает фильтр. "
          "Для предварительного успеха нужны также сокращение ложных сигналов и обнаружения в группе "
          "MAX минимум на двух разных последовательностях. Изменять настройки или отключать тревоги "
          "на основании этой проверки нельзя.\n")
    print("## Что учитывается\n")
    print("Эпизод начинается при первом значении фильтрованной глюкозы ниже 70 мг/дл после трёх "
          "последовательных пригодных показаний не ниже 70 с шагом пять минут. Разрыв сбрасывает счётчик. "
          "Это исследовательское определение. Эпизоды при пропусках данных могут не учитываться. "
          "Для каждого эпизода берутся все пригодные решения за предыдущие 60 минут. Достаточно одного "
          "предупреждения. Если в разных решениях участвовали разные параметры, эпизод входит в смешанную группу. "
          "При отсутствии пригодного решения эпизод учитывается отдельно.\n")
    covered = aggregate["total"] - aggregate["uncovered"]
    print(f"В новых прогонах зарегистрировано {aggregate['total']} эпизодов. Из них с пригодным прогнозом "
          f"— {covered}, без него — {aggregate['uncovered']}. Из {totals['started']} начатых окон "
          f"оценено {totals['complete']}, прервано {totals['censored']}. "
          "Ложные сигналы подсчитаны по пересекающимся окнам, поэтому могут повторяться.\n")
    print("| Группа | Эпизоды | Обнаружено по тренду | С учётом инсулина | С фильтром | Пропуски с фильтром |")
    print("|---|---:|---:|---:|---:|---:|")
    for key in KEYS:
        n, trend, context, trial = (aggregate[f"{key}-{field}"] for field in FIELDS)
        print(f"| {key} | {n} | {trend} | {context} | {trial} | {n-trial} |")
    print("\n## Влияние условий при тех же весах\n")
    print("Таблица показывает, как часто удалось проверить прогноз. Прочие эпизоды нельзя "
          "считать ни успешными прогнозами, ни доказательством ошибки конкретного веса. "
          "Условия могут влиять и на число снижений, и на возможность их анализа.\n")
    print("| Условия | Эпизоды | С прогнозом | Доля | Обнаружено фильтром | Пропущено среди проверяемых |")
    print("|---|---:|---:|---:|---:|---:|")
    for scenario, name in (("База", "Исходные"), ("MEALX_1.6", "Больше еды"), ("CHGISF_1.35", "Выше чувствительность")):
        group = Counter()
        for _, tag, e, _, _ in fresh:
            if tag == scenario:
                group.update(e)
        n = group["total"]
        available = n - group["uncovered"]
        hits = sum(group[k+"-filter"] for k in KEYS)
        rate = f"{100*available/n:.2f}%" if n else "—"
        print(f"| {name} | {n} | {available} | {rate} | {hits} | {available-hits} |")
    print("\n## Проверка на новых данных\n")
    print("Для каждой последовательности отдельно изменены размер еды (MEALX) или чувствительность "
          "симулятора после 28-го дня (CHGISF). Все три сценария связаны. Столбцы MAX относятся "
          "только к эпизодам, где все пригодные решения связаны с MAX.\n")
    print("| Серия | Сценарий | Эпизоды всего | Без прогноза | Окон MAX | Со снижением MAX | Эпизоды MAX | Обнаружено до / после | Убрано ложных окон |")
    print("|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for seed, scenario, e, w, _ in fresh:
        m = w["MAX"]
        print(f"| {seed} | {scenario} | {e['total']} | {e['uncovered']} | {m['complete']} | {m['low']} | "
              f"{e['MAX-count']} | {e['MAX-context']} / {e['MAX-filter']} | {m['context-false']-m['trend-false']} |")
    print("\n## Все параметры по окнам\n")
    print("| Параметр | Оценено | Прервано | Со снижением | Пропуски тренд / с инсулином | Ложные тренд / с инсулином |")
    print("|---|---:|---:|---:|---:|---:|")
    for key, w in windows.items():
        print(f"| {key} | {w['complete']} | {w['censored']} | {w['low']} | {w['trend-miss']} / {w['context-miss']} | "
              f"{w['trend-false']} / {w['context-false']} |")
    anchor = results[0][2]
    print("\n## Почему окна прерваны\n")
    print("Для каждого прерванного окна приводится первая причина остановки. "
          "Расхождение команд означает, что две реализации хотя бы для одной проверки дали "
          "разные результаты. Это не устанавливает, какая из них ошиблась.\n")
    print("| Причина из журнала | Окон | Доля среди прерванных |")
    print("|---|---:|---:|")
    for key, n in totals.most_common():
        if key.startswith("stop-") and n:
            print(f"| {key[5:]} | {n} | {100*n/totals['censored']:.1f}% |")
    print("\n## Контроль воспроизводимости\n")
    print(f"В последовательности 379 воспроизведено окно MAX с пропущенным снижением. Отдельных эпизодов "
          f"в группе MAX — {anchor['MAX-count']}. Показатели симулятора, диагностика весов и окна совпали "
          "при включённом и выключенном WEVENT. Эта пара и контроль CTRL13A исключены из итогов. "
          "Проверено 21 задание по 16 128 шагов без ошибок.\n")
    print("Влияние на расчётную команду не доказывает причину снижения. Вмешательства, плохой сигнал, "
          "неоднозначность модели и другие исключения ограничивают применимость выводов. Проверка не "
          "сравнивает исходы лечения после изменения весов.")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    if args.report:
        report(audit(args.root, args.report))
    else:
        print(batch(args.root), end="")
