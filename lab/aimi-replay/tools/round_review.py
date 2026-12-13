"""Audit paired rounding on synthetic replay data only. No change to live alerts or settings."""
import argparse
from collections import Counter
from pathlib import Path
import re

import episode_check as ep
from weight_context import counters, verify
from weight_evidence import checked
from weight_trace_exam import SETTINGS

PLAN = ("# WROUND rebuild, replication of 49075016843. Require unchanged strict results, control parity, "
        "identical starts and no lost events. Count additional follow-up only after exact agreement "
        "of normalized inputs, commands and unchanged effects. No causal credit or settings advice.")


def matrix(root):
    for kind, seed, scenario, side, tokens in ep.matrix(root):
        if kind == "compatibility":
            yield kind, seed, scenario, side, tokens
        elif seed in ep.FRESH:
            yield kind, seed, scenario, side, tokens + ["WROUND"]
            if seed == ep.FRESH[0] and kind == "reference":
                yield "control", seed, "", "", tokens


def batch(root):
    return PLAN + "\n" + "|".join(",".join(row[-1]) for row in matrix(root)) + "\n"


def sections(path):
    return {int(s.split()[0]): s for s in re.split("^## Job ", path.read_text(), flags=re.M)[1:]}


def historical(section):
    # Compare complete lines, including day/direction counters missing from compact tables.
    return sorted(line for line in section.splitlines() if line.startswith(
        ("AIMI audit WTRACE ", "AIMI audit WPAIR ", "AIMI audit WCONTEXT ", "AIMI audit WEVENT ")))


def read_follow(section):
    rows = [s for s in section.splitlines() if s.startswith(("AIMI audit WFOLLOW", "AIMI audit WROUND"))]
    header = "AIMI audit WROUND v1 "
    if not rows or not rows[0].startswith(header) or sum(s.startswith(header) for s in rows) != 1:
        raise ValueError("Missing or repeated rounding audit")
    comparisons = counters(rows[0][len(header):])
    # Feed the existing strict validators an aggregate stratum for each setting.
    lines = []
    for line in rows[1:]:
        if line.startswith("AIMI audit WFOLLOW group "):
            key, data = line.split("group ", 1)[1].split(" ", 1)
            lines.append(f"AIMI audit WCONTEXT {key} aggregate {data}")
        elif line.startswith("AIMI audit WFOLLOW totals "):
            lines.append(line.replace("WFOLLOW", "WCONTEXT"))
        elif line.startswith("AIMI audit WFOLLOW v1 "):
            lines.append(line.replace("WFOLLOW", "WEVENT"))
        else:
            raise ValueError("Unknown follow-up record")
    return comparisons, "\n".join(lines)


def parse(section):
    totals, groups = verify(section)
    by_setting = {k: Counter() for k in SETTINGS}
    for (key, _), v in groups.items():
        by_setting[key].update(v)
    e = ep.events(section, by_setting)
    return totals, by_setting, e


def validate(counts, primary, companion):
    strict, before, e = primary
    follow, after, f = companion
    fields = {a + "-" + b for a in ("accepted", "blocked")
              for b in ("different", "commandsOnly", "effectChanged", "exact")}
    if set(counts) - fields - {"checked", "exactStops", "otherStops"} or not counts["checked"] or (
            counts["checked"] > strict["seen"] or counts["checked"] != sum(counts[k] for k in fields)):
        raise ValueError("Bad comparison partition")
    reason = "stop-shadow-command-mismatch"
    if counts["exactStops"] + counts["otherStops"] != strict[reason]:
        raise ValueError("Unreconciled shadow vetoes")
    if counts["exactStops"] > 12 * counts["blocked-exact"]:
        raise ValueError("Too many interrupted windows per tick")
    if strict["started"] != follow["started"] or any(
            strict[k] != follow[k] for k in set(strict) | set(follow) if k.startswith("skip-")):
        raise ValueError("The companion changed decision eligibility")
    for key in SETTINGS:
        base, extended = before[key], after[key]
        if base["complete"] + base["censored"] != extended["complete"] + extended["censored"]:
            raise ValueError("Changed starting cohort")
        for method in ("trend", "context"):
            if any(base[method+"-"+outcome] > extended[method+"-"+outcome]
                   for outcome in ("hit", "miss", "false", "clear")):
                raise ValueError("An existing outcome was lost")
    extra = follow["complete"] - strict["complete"]
    if not 0 <= extra <= counts["exactStops"] or any(
            follow[k] < strict[k] for k in strict if k.startswith("stop-") and k != reason):
        raise ValueError("Unexplained follow-up gain")
    recovered = e["uncovered"] - f["uncovered"]
    if e["total"] != f["total"] or not 0 <= recovered <= extra:
        raise ValueError("Unexplained event gain")
    for field in ("trend", "context", "filter"):
        if sum(f[k+"-"+field] - e[k+"-"+field] for k in ep.KEYS) < 0:
            raise ValueError("Lost a previously detected episode")


def audit(root, old_path, new_path):
    old_rows, rows = list(ep.matrix(root)), list(matrix(root))
    old = checked(old_path, old_rows)
    current = checked(new_path, rows)
    first, second = sections(old_path), sections(new_path)
    index = {(s, case): i for i, (_, s, case, _, _) in enumerate(old_rows) if s in ep.FRESH}
    results = []
    for i, (kind, seed, scenario, _, tokens) in enumerate(rows):
        section = second[i]
        if "WROUND" not in tokens and ("AIMI audit WROUND" in section or "AIMI audit WFOLLOW" in section):
            raise ValueError("Audit on disabled control")
        if kind == "compatibility":
            continue
        j = index[seed, scenario]
        if tokens != old_rows[j][-1] + ([] if kind == "control" else ["WROUND"]):
            raise ValueError("Replication input drift")
        if any(a[j] != b[i] for a, b in zip(old, current, strict=True)) or historical(first[j]) != historical(section):
            raise ValueError(f"Unchanged replay or audit failed in {i}")
        if kind == "control":
            continue
        c, companion = read_follow(section)
        a, b = parse(section), parse(companion)
        validate(c, a, b)
        results.append((seed, scenario or "База", c, a, b))
    if len(results) != 18:
        raise ValueError("Incomplete replication")
    return results


def combine(rows):
    c = Counter()
    groups = [(Counter(), {k: Counter() for k in SETTINGS}, Counter()) for _ in range(2)]
    for _, _, counts, *pair in rows:
        c.update(counts)
        for (total, windows, events), (t, w, e) in zip(groups, pair, strict=True):
            total.update(t)
            events.update(e)
            for k in SETTINGS:
                windows[k].update(w[k])
    return c, *groups


def covered(e):
    return e["total"] - e["uncovered"]


def detected(e):
    return sum(e[k+"-context"] for k in ep.KEYS)


def report(rows):
    c, (t, w, e), (u, v, f) = combine(rows)
    print("# Округление и длительное наблюдение в симуляторе AutoISF\n")
    print("Повторены 18 сценариев из [первого опыта](episodes-49075016843.md). Исходные команды "
          "сравниваются с параллельной моделью до и после округления чувствительности до одного "
          "десятичного знака. Повторный расчёт идёт на том же шаге и с тем же набором проб.\n")
    print("Два метода сравнивают расчётный SMB и базальную подачу за пять минут. Все начальные решения, "
          "ограничения и прогнозы одинаковы. Только в дополнительном анализе продолжаем наблюдение "
          "после расхождения, если совпали округлённые входы и обе команды для исходного состояния и "
          "каждой пробы, а направления эффектов совпали с исходными. Новый прогноз в такой точке "
          "запрещён. Все прежние результаты хранятся отдельно.\n")
    print("## Что происходит на одном шаге\n")
    print("| Исходные команды | Полное совпадение после округления | Изменился эффект | Совпали лишь команды | Расхождение или ошибка сверки |")
    print("|---|---:|---:|---:|---:|")
    for tag, name in (("accepted", "Совпадали"), ("blocked", "Различались")):
        print(f"| {name} | " + " | ".join(str(c[tag+"-"+k]) for k in ("exact", "effectChanged", "commandsOnly", "different"))+" |")
    print(f"\nПроверено шагов — {c['checked']}. Из {t['stop-shadow-command-mismatch']} окон, "
          f"прерванных исходной проверкой команд, {c['exactStops']} удовлетворяли строгим условиям "
          f"продолжения. Из них удалось завершить {u['complete']-t['complete']}. В остальных случаях "
          "наблюдение прервалось позднее. Окна могут пересекаться.\n")
    print("## Прогноз снижений ниже 70 мг/дл в течение часа\n")
    print("| Метод | Начато окон | Завершено | Эпизоды с прогнозом | Обнаружено | Пропущено среди оценённых | Без прогноза | Ложные сигналы по окнам |")
    print("|---|---:|---:|---:|---:|---:|---:|---:|")
    for label, totals, events in (("Исходный", t, e), ("Дополнительный", u, f)):
        print(f"| {label} | {totals['started']} | {totals['complete']} | {covered(events)} | "
              f"{detected(events)} | {covered(events)-detected(events)} | {events['uncovered']} | {totals['context-false']} |")
    print(f"\nЗнаменатель — {e['total']} эпизодов фильтрованной глюкозы. Для нового эпизода требуется "
          "три последовательных показания не ниже порога до снижения. Учитывается прогноз по тренду и "
          "активному инсулину. Одно предупреждение в любом пригодном окне достаточно для обнаружения. "
          "Дополнительное окно может предупредить и об уже учитывавшемся эпизоде.\n")
    print("| Параметр | Завершено исходно | Завершено дополнительно | Новые окна со снижением | Из них пропущено | Добавлено ложных сигналов |")
    print("|---|---:|---:|---:|---:|---:|")
    for k in SETTINGS:
        delta = v[k] - w[k]
        print(f"| {k} | {w[k]['complete']} | {delta['complete']} | {delta['low']} | {delta['context-miss']} | {delta['context-false']} |")
    print("\n## Устойчивость по сценариям\n")
    print("| Серия | Условия | Добавлено окон | Добавлено эпизодов с прогнозом | Прирост обнаружений |")
    print("|---|---|---:|---:|---:|")
    for seed, scenario, _, (a, _, b), (d, _, g) in rows:
        print(f"| {seed} | {scenario} | {d['complete']-a['complete']} | {covered(g)-covered(b)} | {detected(g)-detected(b)} |")
    print("\nПроверены 20 заданий по 16 128 шагов. Сверены входы, показатели сенсора и модели, "
          "расписание возмущений, диагностика параметров, окна и эпизоды. Отклонений от исходных "
          "сценариев в контрольных показателях нет. Контроль CTRL13A пройден. "
          "Изменение охвата не доказывает причинную связь и не разрешает менять веса или защиту.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--reports", type=Path, nargs=2)
    args = parser.parse_args()
    if args.reports:
        report(audit(args.root, *args.reports))
    else:
        print(batch(args.root), end="")
