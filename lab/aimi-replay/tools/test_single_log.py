from pathlib import Path
import unittest

from parity.single_review import parse, summary, MODES, SINGLES, LABELS


class SingleLogTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = (Path(__file__).resolve().parents[1] / "results/single-log-689aa356.txt").read_text()
        cls.rows = parse(cls.raw)

    def test_grid(self):
        self.assertEqual(len(LABELS), 164)
        self.assertEqual(len(self.rows), 2624)
        for mode in MODES:
            self.assertEqual(sum(summary(self.rows, mode).values()), 64)

    def test_reject_bad_record(self):
        first, rest = self.raw.split("\n", 1)
        for bad in (rest, self.raw + first, first.replace("1728", "1727") + "\n" + rest):
            with self.assertRaises(ValueError):
                parse(bad)

    def test_support_required_in_each_block(self):
        lines = self.raw.splitlines()
        for i, line in enumerate(lines):
            fields = line.split()
            if fields[2].startswith("switch:"):
                self.assertEqual(fields[4], "0")
                fields[6:] = ["1", "PP+", "single"]
                lines[i] = " ".join(fields)
                break
        with self.assertRaises(ValueError):
            parse("\n".join(lines))

    def test_no_spurious_selection(self):
        for (s, mode, scenario), (_, _, _, answer, _) in self.rows.items():
            if answer != "hold":
                self.assertIn(scenario, SINGLES)
                self.assertEqual(answer, scenario)

    def test_fixed_profile_and_additional_signal(self):
        for mode, expected in zip(MODES, (2, 2, 12, 10)):
            self.assertEqual(summary(self.rows, mode, [0])["correct"], expected)
        for s in range(4):
            for k in SINGLES:
                for weak, strong in (("cmd", "isf"), ("gap", "both")):
                    if self.rows[s, weak, k][3] == k:
                        self.assertEqual(self.rows[s, strong, k][3], k)
