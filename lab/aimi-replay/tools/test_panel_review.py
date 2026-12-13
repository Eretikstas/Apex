from pathlib import Path
import unittest
from parity import panel_review as p

d = p.d
ROOT = Path(__file__).resolve().parents[1] / "results"


class Panels(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.panels = d.load(ROOT), d.parse((ROOT / "extra-689aa356.txt").read_text())

    def test_revision(self):
        for g in d.GROUPS:
            for m in d.STEPS:
                self.assertTrue(p.verified(g, m, p.fixture(g, m, False)))
                for stale in (False, True):
                    self.assertFalse(p.verified(g, m, p.fixture(g, m, True, stale)))

    def test_corruption(self):
        g = d.GROUPS[0]
        events = p.fixture(g, 3, False)
        key = g[0], 0
        data = events[key]
        for bad in (None, data[1:], data[::-1], data + data[-1:], data[:1] + data[:-1]):
            self.assertFalse(p.verified(g, 3, {**events, key: bad}))
        for invalid in ((True, "A"), (2, "A"), (1, "B"), (1, ""), None):
            for event in ((0, invalid, invalid), (0, (1, "A"), invalid)):
                self.assertFalse(p.verified(g, 3, {**events, key: [event] + data[1:]}))
        del events[key]
        self.assertFalse(p.verified(g, 3, events))

    def test_no_recount(self):
        with self.assertRaises(ValueError):
            p.pool(self.panels[0], self.panels[0].copy())

    def test_missing_or_conflicting_stamp(self):
        merged = p.pool(*self.panels)
        for stamps in ((None, None), ((1, "A"), None), ((1, "A"), (2, "A"))):
            for label in d.SINGLE:
                self.assertEqual(p.decide(self.panels, merged, 3, d.GROUPS[0], label, stamps), "hold")

    def test_controls(self):
        for m, result in p.audit(self.panels):
            self.assertEqual(sum(result[k] for k in ("wrong", "other", "mismatch")), 0)
            # Retain regression cases where both evidence sources miss the change.
            self.assertEqual(result["one_panel"], (4, 4, 8, 8, 12)[m-1])
            self.assertEqual(result["rare"], 4 if m == 5 else 0)
            self.assertEqual(result["LOWER"], (4, 3, 3, 1, 0)[m-1])
            self.assertEqual(result["PP"], 4)
