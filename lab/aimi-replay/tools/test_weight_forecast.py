from decimal import Decimal
from pathlib import Path
from unittest import TestCase

from weight_forecast import STEPS, TRAIN, TEST, classify, effects, forecast, matrix
from weight_trace_exam import SETTINGS


class ForecastTest(TestCase):
    def test_exact_step_and_matched_baseline(self):
        rows = list(matrix(Path(__file__).resolve().parents[1] / "results"))
        self.assertEqual(len(rows), 109)
        self.assertEqual(set(TRAIN) & set(TEST), set())
        for seed in TRAIN + TEST:
            group = [row for row in rows if row[1] == seed]
            self.assertEqual(len(group), 18)
            baseline = set(group[1][-1])
            self.assertEqual(baseline - set(group[0][-1]), {"WTRACE", "WSHADOW"})
            for _, _, key, side, tokens in group[2:]:
                pref, middle, *_ = SETTINGS[key]
                self.assertEqual(baseline - set(tokens), {f"{pref}_{middle}"})
                diff = Decimal(STEPS[key]) * (-1 if side == "minus" else 1)
                self.assertEqual(set(tokens) - baseline, {f"{pref}_{Decimal(middle) + diff}"})

    def test_favorable_median_cannot_hide_a_single_worse_outcome(self):
        better = [-1] * 10
        self.assertEqual(classify(forecast([better] * 3)), "улучшение")
        for index in range(10):
            mixed = better.copy()
            mixed[index] = 1
            self.assertEqual(classify(forecast([better, better, mixed])), "неясно")
            self.assertEqual(classify(forecast([mixed] * 3)), "риск")
        self.assertEqual(classify(forecast([[0] * 10] * 3)), "неясно")

    def test_change_is_probe_minus_own_reference(self):
        rows = [("reference", 10, "", "", []), ("reference", 20, "", "", []), ("probe", 10, "PP", "plus", [])]
        summaries = {0: (2, 1, 4, 30, 20, 1), 1: (1,) * 6, 2: (1, 2, 3, 35, 18, 2)}
        body = {0: (8064, 50, 20, 100, 8, 3, 500), 2: (8064, 49, 22, 97, 7, 4, 490)}
        result = effects(rows, {i: tuple(map(Decimal, v)) for i, v in summaries.items()},
                         {i: tuple(map(Decimal, v)) for i, v in body.items()})
        self.assertEqual(result[10, "PP", "plus"], (-1, 1, -1, -2, -1, 2, -3, -1, 1, -10))
