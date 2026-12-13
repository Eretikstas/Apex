from pathlib import Path
import unittest

from parity import dual_review as d
from parity import lower_extension as lower

ROOT = Path(__file__).resolve().parents[1] / "results"


class DualTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = d.load(ROOT)

    def test_replication(self):
        _, old = lower.load_validation(ROOT)
        for (m, s, mode, label), pair in self.rows.items():
            if mode != "repeat" or label not in d.LOWER:
                continue
            for i, b in enumerate(pair):
                a = old[m, "0.0", s, i, label]
                self.assertEqual((b.ticks, b.changed, b.visible, b.streams, b.fits),
                                 (a.ticks, a.changed, a.full, a.streams, a.fits))

    def test_static_cases(self):
        for m in d.STEPS:
            for mode in d.MODES:
                stats = d.summary(self.rows, m, mode)
                self.assertEqual(stats["wrong"] + stats["other"], 0)
                for g in d.GROUPS:
                    for label in d.SINGLE:
                        records = {s: self.rows[m, s, mode, label] for s in g}
                        log = {(s, j): [d.Epoch(0, 420, "rev")] for s in g for j in range(24)}
                        self.assertEqual(d.guarded(records, log), d.signature(self.rows, m, g, mode, label))
                        self.assertEqual(d.guarded(records, None)[0], "hold")

    def test_changed_revision_during_missing_segment(self):
        for m in d.STEPS:
            for g in d.GROUPS:
                for label in d.PULSES:
                    records = {s: self.rows[m, s, "cut", label] for s in g}
                    log = {(s, j): [d.Epoch(0, 420, "rev")] for s in g for j in range(24)}
                    log[g[0], 0] = [d.Epoch(0, 180, "rev"), d.Epoch(180, 210, "new"),
                                    d.Epoch(210, 420, "rev")]
                    self.assertEqual(d.guarded(records, log)[1], "unstable-history")

    def test_false_single_is_possible(self):
        # Censoring a known interruption can make a transient pair identical to a single.
        for m in d.STEPS:
            for s in range(12, 20):
                for label in d.PULSES:
                    if label.startswith("rare:"):
                        self.assertEqual(self.rows[m, s, "cut", label],
                                         self.rows[m, s, "cut", label.split(":")[1]])

    def test_intervals(self):
        self.assertTrue(d.stable([d.Epoch(0, 180, "a"), d.Epoch(180, 420, "a")]))
        for pieces in [[], [(0, 420, "")], [(0, 419, "a")], [(1, 420, "a")],
                       [(0, 140, "a"), (141, 420, "a")], [(0, 140, "a"), (139, 420, "a")],
                       [(0, 140, "a"), (140, 420, "b")], [(0, 421, "a")]]:
            self.assertFalse(d.stable([d.Epoch(*part) for part in pieces]))

    def test_archive(self):
        raw = (ROOT / "dual-689aa356.txt").read_text()
        line, rest = raw.split("\n", 1)
        for bad in (rest, raw + line, line + ",bad\n" + rest):
            with self.assertRaises(ValueError):
                d.parse(bad)

    def test_complete_vs_stale(self):
        for m in d.STEPS:
            verified = d.guarded_counts(self.rows, m, "complete")
            self.assertEqual(verified["false"], 0)
            self.assertEqual(verified["unstable-history"], 32)
            missing = d.guarded_counts(self.rows, m, "unknown")
            self.assertEqual(missing["unknown-history"], 52)
        self.assertGreater(d.guarded_counts(self.rows, 3, "stale")["false"], 0)

    def test_forged_views(self):
        group = d.GROUPS[0]
        full = {s: self.rows[3, s, "all", "PP+"] for s in group}
        log = d.history_fixture(group, "constant")
        self.assertEqual(d.screen(full, full, log)[1], "inconsistent-views")
        log[group[0], 0] = [d.Epoch(0, 420, "other")]
        self.assertEqual(d.guarded(full, log)[1], "mixed-history")
