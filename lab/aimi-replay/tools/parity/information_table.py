"""Descriptive evidence and hidden-change diagnostics. No setting suggestions."""
import csv
from pathlib import Path
import sys
if __package__:
    from . import information_review as a
else:
    import information_review as a

COMPARISONS = ((0,), (1,), (2,), (3,), (4,), (1,3), (2,4))


def evidence(rows,m,g,designs,k):
    blocks = [rows[d,m,s,k] for d in designs for s in g]
    return [sum(b.streams for b in side) for side in zip(*blocks)]


def alternatives(rows,m,g,designs,k):
    """Count simulated transient rivals matching the candidate's full aggregate records.
    This is an offline collision check. It cannot certify absence of other changes.
    """
    hits = 0
    for other in a.RARE:
        if other.split(":")[2] != k:
            continue
        for d in designs:
            if all(rows[d,m,s,other] == rows[d,m,s,k] for s in g):
                hits += 1
    return hits


def diagnostics(rows,m,g,designs,k):
    answer = a.signature(rows,m,g,designs,[k]*len(designs))
    support = evidence(rows,m,g,designs,k)
    if answer == "hold":
        return support, None, "недостаточно подтверждений"
    aliases = alternatives(rows,m,g,designs,answer)
    if aliases:
        status = "совпадает со смешанным сценарием"
    elif min(support)==3:
        status = "ровно на пороге"
    else:
        status = "выше порога"
    return support, aliases, status


def write(rows,out):
    w = csv.writer(out,delimiter=";",lineterminator="\n")
    w.writerow(["Цикл, мин","Серии","Группа","Проверяемое изменение","Кривых А","Кривых Б",
                "Совпадений со смешанными случаями","Результат модели"])
    for m in a.c.STEPS:
        for ds in COMPARISONS:
            for g in a.c.GROUPS:
                for k in a.ARMS:
                    support, aliases, status = diagnostics(rows,m,g,ds,k)
                    w.writerow([m,"+".join(map(str,ds)),g[0],k,*support,aliases,status])


if __name__ == "__main__":
    write(a.parse(Path(sys.argv[1]).read_text()),sys.stdout)
