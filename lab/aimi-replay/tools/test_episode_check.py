from collections import Counter
from pathlib import Path
from unittest import TestCase

from context_confirmation import SEEDS, REPLICATION, DURATION, LIMIT
from episode_check import FRESH, SETTINGS, matrix, events, decide


class EpisodeTest(TestCase):
    def setUp(self):
        self.w = {k: Counter() for k in SETTINGS}
        self.w["MAX"].update({"low": 3, "context-hit": 3, "trend-miss": 3, "context-false": 6})
        self.prefix = "AIMI audit WEVENT v1 "

    def test_batch(self):
        self.assertEqual(len(set(FRESH)), 6)
        self.assertFalse(set(FRESH) & set(SEEDS + REPLICATION + DURATION + LIMIT + (251,)))
        rows = list(matrix(Path(__file__).resolve().parents[1] / "results"))
        self.assertEqual(len(rows), 21)
        self.assertEqual(rows[0][-1], rows[1][-1] + ["WEVENT"])
        self.assertIn("CTRL13A", rows[-1][-1])
        for i in range(2, 20, 3):
            base, meal, sensitivity = rows[i:i+3]
            self.assertEqual(set(meal[-1]) ^ set(base[-1]), {"MEALX_1.4", "MEALX_1.6"})
            self.assertEqual(set(sensitivity[-1]) ^ set(base[-1]), {"CHGISF_1.2", "CHGISF_1.35"})

    def test_one_lost_event_despite_three_windows(self):
        e = events(self.prefix + "total=5 uncovered=4 MAX-count=1 MAX-context=1", self.w)
        self.assertEqual(decide([(479, "", e, self.w, {})]), ("REJECT", 6, 3, 1, 0))

    def test_missing_or_corrupt_evidence(self):
        for body in ("", "total=1 total=1", "total=1", "total=0 PP-count=1", "total=0 unknown=1",
                     "total=1 MAX-count=1 MAX-context=1 MAX-filter=1", "total=1 MAX-count=1 MAX-trend=1",
                     "total=1 PP-count=1 PP-context=1", "total=4 MAX-count=4 MAX-context=4",
                     "total=2 mixed-count=2", "total=0\n"+self.prefix+"total=0"):
            with self.subTest(body=body), self.assertRaises(ValueError):
                events(self.prefix + body, self.w)

    def test_mixed_loss_blocks_even_with_independent_hits(self):
        self.w["MAX"].update({"trend-hit": 3, "trend-miss": -3})
        e = events(self.prefix + "total=1 MAX-count=1 MAX-context=1 MAX-trend=1 MAX-filter=1", self.w)
        row = (479, "", e, self.w, {})
        anchor = (379, "", e, self.w, {})
        self.assertEqual(decide([anchor, row, row])[0], "HOLD")
        fresh = (487, "", e, self.w, {})
        self.assertEqual(decide([anchor, row, fresh])[0], "SCREEN")
        mixed = Counter({"mixed-count": 1, "mixed-context": 1})
        self.assertEqual(decide([row, fresh, (491, "", mixed, self.w, {})])[0], "REJECT")

    def test_no_positive_examples_means_hold(self):
        self.w["MAX"].clear()
        self.w["MAX"]["context-false"] = 10
        self.assertEqual(decide([(s, "", Counter(), self.w, {}) for s in FRESH]),
                         ("HOLD", 60, 0, 0, 0))
