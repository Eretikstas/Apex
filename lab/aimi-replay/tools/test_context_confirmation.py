from collections import Counter
from pathlib import Path
from unittest import TestCase

from context_confirmation import REPLICATION, SEEDS, matrix, method, score_group


class ConfirmationTest(TestCase):
    def test_strictly_matched_pairs(self):
        rows = list(matrix(Path(__file__).resolve().parents[1] / "results"))
        self.assertEqual(len(rows), 19)
        self.assertEqual(len(set(SEEDS)), 9)
        self.assertNotIn(251, SEEDS)
        self.assertIn("CTRL13A", rows[-1][-1])
        for i, seed in enumerate(SEEDS):
            baseline, challenge = rows[2*i:2*i+2]
            self.assertIn(f"SEED_{seed}", baseline[-1])
            self.assertIn("WCONTEXT", baseline[-1])
            self.assertEqual(set(challenge[-1]) - set(baseline[-1]), {"UNLOG_30"})
            self.assertEqual(set(baseline[-1]) - set(challenge[-1]), set())

    def test_rule_uses_only_predecision_situation(self):
        self.assertEqual(method("postmeal-rise-active-smb"), "trend")
        for other in ("postmeal-fall-active-smb", "postmeal-rise-active-both",
                      "absorbing-rise-active-smb", "postmeal-rise-mixed-smb"):
            self.assertEqual(method(other), "context")
        with self.assertRaises(ValueError):
            method("postmeal-rise-active-unknown")

    def test_both_lost_hits_and_avoided_false_alarms_are_counted(self):
        counts = Counter({"trend-hit": 1, "trend-miss": 1, "trend-clear": 1,
                          "context-hit": 2, "context-false": 1})
        results = score_group({("PP", "postmeal-rise-active-smb"): counts,
                               ("DURA", "absorbing-rise-active-smb"): counts})
        self.assertEqual(results, Counter(hit=3, miss=1, false=1, clear=1))
        counts["trend-hit"] = 3
        with self.assertRaises(ValueError):
            score_group({("PP", "postmeal-rise-active-smb"): counts})

    def test_replication_is_disjoint_and_changes_only_the_trend_condition(self):
        self.assertFalse(set(SEEDS + (251,)) & set(REPLICATION))
        self.assertEqual(len(set(REPLICATION)), 9)
        root = Path(__file__).resolve().parents[1] / "results"
        for first, second in zip(matrix(root), matrix(root, REPLICATION), strict=True):
            self.assertEqual(first[0], second[0])
            self.assertEqual([x for x in first[-1] if not x.startswith("SEED_")],
                             [x for x in second[-1] if not x.startswith("SEED_")])
        for trend in ("fall", "rise", "turn", "flat"):
            self.assertEqual(method(f"postmeal-{trend}-active-smb", True), "trend")
            self.assertEqual(method(f"postmeal-{trend}-active-both", True), "context")
            self.assertEqual(method(f"fasting-{trend}-active-smb", True), "context")
            self.assertEqual(method(f"absorbing-{trend}-active-smb", True), "context")
