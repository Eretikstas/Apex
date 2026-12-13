from pathlib import Path
import unittest

from parity.range_review import GROUPS, MODES, LABELS, SINGLES, transient, Block, audit, decide, identify, parse
from parity.single_review import parse as single_parse

ROOT = Path(__file__).resolve().parents[1] / "results"


class RangeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = "".join((ROOT / f"ranges-{i}-689aa356.txt").read_text() for i in range(3))
        cls.data = parse(cls.raw)

    def test_exact_prior_reproduction(self):
        old = single_parse((ROOT / "single-log-689aa356.txt").read_text())
        for key, (a, b, size, answer, reason) in old.items():
            left, right = self.data[key]
            fits = left.fits & right.fits
            self.assertEqual((left.streams, right.streams, len(fits)), (a, b, size), key)
            recovered = next(iter(fits)) if min(a, b) >= 3 and len(fits) == 1 and fits <= SINGLES else "hold"
            self.assertEqual(answer, recovered, key)

    def test_negative_controls(self):
        for g in GROUPS:
            for m in MODES:
                stats = audit(self.data, g, m)
                self.assertEqual(stats["false_revert"] + stats["wrong"] + stats["false_control"], 0)
                self.assertEqual(sum(stats.values()), 16)

    def test_gaps_cannot_add_information(self):
        for g in GROUPS:
            for k in SINGLES:
                for weak, strong in (("gap", "cmd"), ("both", "isf"), ("gap", "both")):
                    if decide(self.data, g, weak, k)[0] == k:
                        self.assertEqual(decide(self.data, g, strong, k)[0], k)

    def test_corrupt_input(self):
        first, rest = self.raw.split("\n", 1)
        for raw in (rest, self.raw + first, first.replace("864:", "863:", 1) + "\n" + rest):
            with self.assertRaises(ValueError):
                parse(raw)

    def test_both_blocks_must_agree_independently(self):
        def sample(*names):
            return Block(864, 3, 10, 4, frozenset(names))
        a = sample("LOWER+")
        b = sample("LOWER+", "HIGHER+")
        def check(left, right):
            return identify({s: (left, right) for s in GROUPS[0]})[0]
        self.assertEqual(check(a, a), "LOWER+")
        self.assertEqual(check(a, b), "hold")
        self.assertEqual(check(a, sample("LOWER-")), "hold")
        self.assertEqual(check(a, sample()), "hold")
        self.assertEqual(identify({0: (a, a)})[0], "hold")

    def test_visible_subset(self):
        for (s, mode, k), pair in self.data.items():
            if k in SINGLES:
                for b in pair:
                    self.assertLessEqual(b.visible, b.changed)
                    self.assertIn(k, b.fits)

    def test_intermittent_second_weight(self):
        for g in GROUPS:
            for mode in MODES:
                scores = transient(self.data, g, mode)
                self.assertEqual(scores["total"], 896)
                self.assertEqual(scores["strict"], 0)

    def test_local_ambiguity_veto(self):
        a = Block(864, 3, 10, 4, frozenset({"LOWER+"}))
        b = Block(864, 3, 10, 4, frozenset({"LOWER+", "LOWER+/HIGHER-"}))
        records = {s: (a, a) for s in GROUPS[0]}
        records[1] = (b, b)
        self.assertEqual(identify(records, local=False)[0], "LOWER+")
        self.assertEqual(identify(records), ("hold", "local-ambiguity"))
        records[4] = records.pop(1)
        self.assertEqual(identify(records), ("hold", "incomplete"))
