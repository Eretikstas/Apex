"""One row per artificial single-change task. Output never includes patient data."""
import csv
from pathlib import Path
import sys

if __package__:
    from . import cadence_review as audit
else:
    import cadence_review as audit


def cases(data):
    for step in audit.STEPS:
        for group in audit.GROUPS:
            for label in sorted(audit.prior.SINGLES):
                records = {s: tuple(b.block(True) for b in data[step, s, label]) for s in group}
                answer, reason = audit.prior.identify(records)
                support = [sum(pair[i].streams for pair in records.values()) for i in (0, 1)]
                if answer == "hold":
                    result = "отказ"
                elif answer != label:
                    result = "ошибка"
                elif min(support) == 3:
                    result = "верно, ровно на пороге"
                else:
                    result = "верно, выше порога"
                yield [step, group[0], group[-1], label, *support, answer, reason, result]


def write(data, out):
    w = csv.writer(out, delimiter=";", lineterminator="\n")
    w.writerow(["Цикл, мин", "Первая серия", "Последняя серия", "Тестовое изменение",
                "Подтверждения А", "Подтверждения Б", "Ответ", "Код", "Итог"])
    w.writerows(cases(data))


if __name__ == "__main__":
    write(audit.load(Path(sys.argv[1])), sys.stdout)
