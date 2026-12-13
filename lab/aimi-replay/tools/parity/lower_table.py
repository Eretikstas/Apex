"""Readable synthetic LOWER evidence ledger. No clinical records or output."""
import csv
from pathlib import Path
import sys
if __package__:
    from . import lower_extension as ext
else:
    import lower_extension as ext

NAMES = {"1.0": "Исходная частота", "0.5": "Замедление", "0.0": "Смешанная частота"}


def format_result(result, label):
    if result.answer != "hold" and result.answer != label:
        return "ошибка"
    if result.reason == "threshold":
        return "верно, ровно на пороге"
    if result.reason == "supported":
        return "верно, выше порога"
    return "отказ"


def cases(root):
    for title, load, speeds in [("Разработка", ext.load, ext.SPEEDS),
                                ("Проверка", ext.load_validation, ext.VALIDATION)]:
        base, extra = load(root)
        for m, g, k, f, old, fresh, joint in ext.compare(base, extra, speeds):
            group = tuple(range(g, g + 4))
            obs = [extra[m, f, s, side, k] for s in group for side in (0, 1)]
            counts = [sum(getattr(b, attr) for b in obs) for attr in
                      ("ticks", "changed", "affected", "short", "full", "streams")]
            out = [title, m, f"{g}–{g+3}", k, NAMES[f], *counts]
            for r in (old, fresh, joint):
                out.extend([*(r.support or ("", "")), format_result(r, k), r.reason])
            yield out


def write(root, out):
    w = csv.writer(out, delimiter=";", lineterminator="\n")
    header = ["Набор", "Цикл, мин", "Серии", "Тестовое изменение", "Волны",
              "Новых шагов", "Изменился ISF", "Кривых с изменением ISF",
              "Разница до цикла", "Разница с длительностью", "Кривых с изменением команд"]
    for phase in ("Исходно", "Дополнение отдельно", "Вместе"):
        header.extend(phase + " — " + k for k in ("поддержка А", "поддержка Б", "итог", "код"))
    w.writerow(header)
    w.writerows(cases(root))


if __name__ == "__main__":
    write(Path(sys.argv[1]), sys.stdout)
