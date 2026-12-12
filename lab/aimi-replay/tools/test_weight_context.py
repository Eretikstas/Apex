from pathlib import Path
from unittest import TestCase

from weight_context import matrix, verify


class ContextTest(TestCase):
    def test_six_matched_scenarios_and_compatibility(self):
        rows = list(matrix(Path(__file__).resolve().parents[1] / "results"))
        self.assertEqual(len(rows), 13)
        self.assertIn("CTRL13A", rows[-1][-1])
        for i in range(0, 12, 2):
            self.assertEqual(rows[i][-1] + ["WCONTEXT"], rows[i + 1][-1])
            self.assertIn("WSHADOW", rows[i][-1])
            self.assertNotIn("WCONTEXT", rows[i][-1])

    def test_outcome_accounting(self):
        lines = (
            "AIMI audit WCONTEXT totals seen=16128 started=3 skip-outside=16125 complete=2 "
            "censored=1 stop-meal-entry=1 trend-miss=1 trend-clear=1 context-hit=1 context-false=1\n"
            "AIMI audit WCONTEXT PP absorbing-rise-active-both complete=2 low=1 censored=1 "
            "trend-miss=1 trend-clear=1 context-hit=1 context-false=1\n"
        )
        totals, groups = verify(lines)
        self.assertEqual(totals["censored"], 1)
        self.assertEqual(groups["PP", "absorbing-rise-active-both"]["context-hit"], 1)
        for defect in ("seen=16128", "stop-meal-entry=1", "low=1", "context-hit=1", "complete=2"):
            with self.subTest(defect=defect), self.assertRaises(ValueError):
                verify(lines.replace(defect, "", 1))
        with self.assertRaises(ValueError):
            verify(lines + lines.splitlines()[1])
