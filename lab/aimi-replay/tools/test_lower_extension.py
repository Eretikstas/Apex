from dataclasses import replace
from pathlib import Path
import unittest

from parity import lower_extension as ext

ROOT = Path(__file__).resolve().parents[1] / "results"


class LowerExtensionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.base, cls.extra = ext.load(ROOT)
        cls.first = ext.original(cls.base, 3, ext.audit.GROUPS[0], "LOWER-")
        cls.second = ext.followup(cls.extra, 3, "1.0", ext.audit.GROUPS[0], "LOWER-")

    def test_grid(self):
        results = list(ext.compare(self.base, self.extra))
        self.assertEqual(len(results), 40)
        for m, g, label, speed, before, extra, combined in results:
            for d in (before, extra, combined):
                self.assertIn(d.answer, (label, "hold"))
                if d.answer == label:
                    self.assertGreaterEqual(min(d.support), 3)
            if combined.answer != "hold":
                self.assertEqual(combined.support, tuple(x+y for x, y in zip(before.support, extra.support)))

    def test_reject_reuse_and_mixing(self):
        for second in (self.first, self.second, ext.followup(self.extra, 5, "1.0", ext.audit.GROUPS[0], "LOWER-")):
            if second is self.second:
                self.assertEqual(ext.assess(second, second).reason, "provenance")
            else:
                self.assertEqual(ext.assess(self.first, second).reason, "provenance")
        other = ext.followup(self.extra, 3, "0.5", ext.audit.GROUPS[0], "LOWER-")
        self.assertEqual(ext.assess(self.first, {**self.second, 13: other[13]}).reason, "provenance")

    def test_reject_missing_or_ambiguous_block(self):
        second = self.second.copy()
        del second[13]
        self.assertEqual(ext.assess(self.first, second).reason, "incomplete")
        second[13] = tuple(replace(b, fits=frozenset({"LOWER-", "LOWER+"})) for b in self.second[13])
        self.assertEqual(ext.assess(self.first, second).reason, "local")

    def test_no_isf_only_support(self):
        blank = {k: tuple(replace(b, streams=0) for b in pair) for k, pair in self.first.items()}
        self.assertEqual(ext.assess(blank).answer, "hold")

    def test_negative_joins(self):
        self.assertEqual(ext.controls(self.base, self.extra), {"flip": 160, "mixed": 6600, "false": 0})

    def test_corruption(self):
        raw = (ROOT / "lower-followup-689aa356.txt").read_text()
        line, rest = raw.split("\n", 1)
        for content in [rest, raw + line, line + ",bad\n" + rest]:
            with self.assertRaises(ValueError):
                ext.parse(content)

    def test_validation_controls(self):
        base, validation = ext.load_validation(ROOT)
        c = ext.controls(base, validation, ext.VALIDATION)
        self.assertEqual(c, {"flip": 240, "mixed": 9900, "false": 0})

    def test_validation_grid(self):
        base, validation = ext.load_validation(ROOT)
        comparisons = list(ext.compare(base, validation, ext.VALIDATION))
        self.assertEqual(len(comparisons), 60)
        for m, g, label, speed, before, extra, combined in comparisons:
            self.assertIn(combined.answer, ("hold", label))
            if combined.answer != "hold":
                self.assertGreaterEqual(min(combined.support), 3)
                self.assertEqual(combined.support, tuple(x+y for x, y in zip(before.support, extra.support)))
            if speed == "0.0" and m == 3:
                self.assertEqual(before.answer == label, g == 12 and label == "LOWER-")

    def test_ledger(self):
        from parity.lower_table import cases
        table = list(cases(ROOT))
        self.assertEqual(len(table), 100)
        self.assertEqual(len({tuple(row[:5]) for row in table}), 100)
        for row in table:
            self.assertEqual(len(row), 23)
            self.assertLessEqual(row[10], row[7])
            self.assertLessEqual(row[8], row[9])
