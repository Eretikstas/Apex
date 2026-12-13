from pathlib import Path
import unittest

from parity.review import parse, summary, SINGLES, PAIRS


class ParityTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = (Path(__file__).resolve().parents[1] / "results/parity-689aa356.txt").read_text()
        cls.counts, cls.rows = parse(cls.raw)

    def test_alignment(self):
        for c in self.counts.values():
            self.assertEqual(c["shadow-isf"], c["shadow-long"])
            for key in ("aligned-isf", "isolated-cmd", "isolated-isf", "pairs-different"):
                self.assertEqual(c[key], 0)
            self.assertGreater(c["aligned-cmd"], 0)

    def test_strict(self):
        self.assertEqual((len(SINGLES), len(PAIRS)), (16, 112))
        t = summary(self.rows, "strict")
        self.assertEqual([t[k] for k in ("correct", "weak", "ambiguous", "wrong", "false_pair", "false_context")],
                         [49, 4, 11, 0, 0, 0])
        self.assertEqual(summary(self.rows, "strict", [3])["correct"], 2)

    def test_double_changes(self):
        self.assertEqual(summary(self.rows, "commands")["false_pair"], 11)
        self.assertEqual(self.rows[3, "commands", "PP+/HIGHER-"][4], "PP+")
        self.assertEqual(self.rows[3, "strict", "PP+/HIGHER-"][4], "hold")

    def test_incomplete_or_duplicate(self):
        for raw in (self.raw.rsplit("\n", 2)[0], self.raw + self.raw.splitlines()[-1]):
            with self.assertRaises(ValueError):
                parse(raw)

    def test_weak_cannot_vote(self):
        bad = self.raw.replace("hold weak", "PP+ single", 1)
        with self.assertRaises(ValueError):
            parse(bad)
