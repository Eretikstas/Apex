from decimal import Decimal
from pathlib import Path
from unittest import TestCase

from paired_review import (ARMS, CONTROLS, DEVELOPMENT, FRESH, Screen, assessment, contrast,
                           ep, matrix, outcomes, wf, SETTINGS)


def vectors():
    # Orthogonal, unambiguous artificial signals with no relation to a patient's data.
    return {key: tuple(10 if i == j else 0 for j in range(len(ARMS))) for i, key in enumerate(ARMS)}


class PairedReviewTest(TestCase):
    def setUp(self):
        self.items = vectors()
        self.examples = {(seed, k): v for seed in DEVELOPMENT for k, v in self.items.items()}
        self.negatives = {(s, (label, "")): (0,) * len(ARMS) for s in ep.FRESH
                          for label in ("MEALX_1.6", "CHGISF_1.35")}
        self.observed = {(seed, arm): (-1,) * 10 for seed in (*DEVELOPMENT, FRESH) for arm in ARMS}
        self.predictions = {arm: arm for arm in ARMS} | {(c, ""): None for c in CONTROLS}

    def test_only_one_known_change_in_each_arm(self):
        rows = list(matrix(Path(__file__).resolve().parents[1] / "results"))
        self.assertEqual(len(rows), 20)
        self.assertNotIn(FRESH, DEVELOPMENT + ep.FRESH)
        self.assertEqual({(k, s) for tag, _, k, s, _ in rows if tag == "probe"}, set(ARMS))
        self.assertIn("CTRL13A", rows[-1][-1])
        base = set(rows[0][-1])
        for kind, seed, key, side, tokens in rows[1:-1]:
            self.assertEqual(seed, FRESH)
            self.assertEqual(len(tokens), len(set(tokens)))
            if kind == "negative":
                self.assertIn(key, CONTROLS)
                self.assertEqual(set(tokens) ^ base, {key})
            else:
                token, mid, *_ = SETTINGS[key]
                value = Decimal(mid) + Decimal(wf.STEPS[key]) * (1 if side == "plus" else -1)
                self.assertEqual(base - set(tokens), {f"{token}_{mid}"})
                self.assertEqual(set(tokens) - base, {f"{token}_{value}"})

    def test_cycle_contrast_ignores_diagnostic_labels(self):
        a = {k: (16, 4, "up") for k in SETTINGS}
        b = {k: (16, 4, "down") for k in SETTINGS}
        self.assertEqual(contrast(a, b), (0,) * 16)
        with self.assertRaises(ValueError):
            contrast(a, {})

    def test_success_is_possible_but_unseen_distances_are_blocked(self):
        screen = Screen(self.examples, self.negatives)
        for label, x in self.items.items():
            self.assertEqual(screen.predict(x), label)
            self.assertIsNone(screen.predict(tuple(2*v for v in x)))
            self.assertFalse(assessment(label, self.observed, screen, self.predictions)[1])
        self.assertIsNone(screen.predict((0,) * 16))
        with self.assertRaises(ValueError):
            screen.predict((float("nan"),) * 16)

    def test_single_false_match_blocks_class(self):
        self.negatives[next(iter(self.negatives))] = self.items[ARMS[0]]
        screen = Screen(self.examples, self.negatives)
        self.assertFalse(screen.eligible(ARMS[0]))
        self.assertIsNone(screen.predict(self.items[ARMS[0]]))
        self.assertTrue(screen.eligible(ARMS[1]))

    def test_unanimous_but_confoundable_label_is_withheld(self):
        from paired_review import explain
        from contextlib import redirect_stdout
        from io import StringIO
        pp = ("PP", "minus")
        self.negatives[next(iter(self.negatives))] = self.items[pp]
        screen = Screen(self.examples, self.negatives)
        with redirect_stdout(StringIO()) as out:
            explain(screen, {(c, ""): self.items[pp] for c in CONTROLS})
        self.assertEqual(out.getvalue().count("| PP − | 6 | 0 | 1 | отказ |"), 2)

    def test_control_error_vetoes_even_unrelated_label(self):
        screen = Screen(self.examples, self.negatives)
        for key in [(CONTROLS[0], ""), ARMS[1]]:
            answers = self.predictions | {key: ARMS[-1]}
            self.assertTrue(assessment(ARMS[0], self.observed, screen, answers)[1])

    def test_report_consumes_forecast_keys_end_to_end(self):
        from paired_review import keyed_effects, report
        from contextlib import redirect_stdout
        from io import StringIO
        rows = [("reference", s, "", "", []) for s in (*DEVELOPMENT, FRESH)]
        rows += [("probe", s, k, side, []) for s in (*DEVELOPMENT, FRESH) for k, side in ARMS]
        sensor = {i: (Decimal(2 if row[0] == "reference" else 1),)*6 for i, row in enumerate(rows)}
        body = {i: (8064,)+sensor[i] for i in sensor}
        changes = keyed_effects(rows, sensor, body)
        self.assertEqual(changes, self.observed)
        with redirect_stdout(StringIO()) as out:
            report(Screen(self.examples, self.negatives), changes, self.predictions)
        self.assertIn("прошло 16 из 16", out.getvalue())

    def test_incomplete_or_conflicting_evidence_does_not_pass(self):
        screen = Screen(self.examples, self.negatives)
        for j in range(10):
            row = [-1]*10
            row[j] = 1
            self.observed[FRESH, ARMS[0]] = row
            self.assertIn("ухудшение", assessment(ARMS[0], self.observed, screen, self.predictions)[1])
        self.assertEqual(outcomes([0]*4+[-1]*6), "inconclusive")
        with self.assertRaises(ValueError):
            outcomes([0]*9+[float("inf")])
        self.observed.pop((FRESH, ARMS[1]))
        with self.assertRaises(ValueError):
            assessment(ARMS[0], self.observed, screen, self.predictions)
        self.negatives.popitem()
        with self.assertRaises(ValueError):
            Screen(self.examples, self.negatives)
