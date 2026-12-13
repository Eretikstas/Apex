from pathlib import Path
import unittest

from parity import three_review as audit

ROOT = Path(__file__).resolve().parents[1] / "results"


class ThreeMinuteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows, cls.options = audit.load(ROOT)
        cls.raw = (ROOT / "three-fit-689aa356.txt").read_text()

    def test_equal_period_different_ticks(self):
        self.assertEqual(len(self.rows), 160)
        self.assertEqual(sum(r["ticks"] for r in self.rows.values()), 20 * 24 * 120 * 2)
        for s in range(20):
            for side in range(2):
                count = audit.low.retained(s, side, 5)
                self.assertEqual(count, audit.low.prior.expected(s, "both", side))
        with self.assertRaises(ValueError):
            audit.low.parse((ROOT / "lower-689aa356.txt").read_text(), 3)
        with self.assertRaises(ValueError):
            audit.low.parse((ROOT / "three-689aa356.txt").read_text(), 5)

    def test_only_compatible_label(self):
        for g in audit.low.GROUPS:
            for k in audit.low.NAMES:
                before = audit.check(self.rows, self.options, g, k, False)[0]
                after = audit.check(self.rows, self.options, g, k, True)[0]
                self.assertIn(after, (k, "hold"))
                self.assertIn(before, (after, "hold"))
                if min(audit.low.support(self.rows, g, k, "fullStreams")) < 3:
                    self.assertEqual(after, "hold")

    def test_corrupt_choices(self):
        first, rest = self.raw.split("\n", 1)
        for text in (rest, self.raw + first, first + ",other\n" + rest):
            with self.assertRaises(ValueError):
                audit.parse(text, self.rows)

    def test_counter_and_projection(self):
        for r in self.rows.values():
            self.assertLessEqual(r["projected"] + r["durationOnly"] + r["rateOnly"], r["isf"])
            self.assertLessEqual(r["shortStreams"], r["fullStreams"])
