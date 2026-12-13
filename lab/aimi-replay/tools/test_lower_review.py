from pathlib import Path
import unittest

from parity import lower_review as audit

ROOT = Path(__file__).resolve().parents[1] / "results"


class LowerReviewTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = (ROOT / "lower-689aa356.txt").read_text()
        cls.rows, cls.prior = audit.load(ROOT)

    def test_replication(self):
        audit.reconcile(self.rows, self.prior)
        bad = {k: v.copy() for k, v in self.rows.items()}
        bad[1, "LOWER-", 0, "kept"]["shortStreams"] += 1
        with self.assertRaises(ValueError):
            audit.reconcile(bad, self.prior)

    def test_coverage(self):
        self.assertEqual(len(self.rows), 160)
        self.assertEqual(sum(r["ticks"] for r in self.rows.values()), 69120)
        for group in audit.GROUPS:
            for label in audit.NAMES:
                t = audit.totals(self.rows, group, label)
                self.assertEqual(t["ticks"], 4454 if group[0] < 12 else 4455)
                self.assertLessEqual(t["shortStreams"], t["fullStreams"])

    def test_invalid_archive(self):
        first, rest = self.raw.split("\n", 1)
        fields = first.split()
        for bad in (rest, self.raw + first, first + " unknown=1\n" + rest,
                    " ".join(fields[:4] + ["13", "13"] + fields[6:]) + "\n" + rest,
                    first + " durationOnly=1\n" + rest):
            with self.assertRaises(ValueError):
                audit.parse(bad)

    def test_control_bound(self):
        self.assertEqual(audit.control_bound(self.prior),
                         {"ordinary": 0, "revert": 0, "intermittent": 0})

    def test_unregistered_groups_cannot_claim_identification(self):
        for g in [(0, 1, 2, 4), (20, 21, 22, 23)]:
            with self.assertRaises(ValueError):
                audit.retrospective(self.rows, self.prior, g, "LOWER+")

    def test_retrospective_evidence(self):
        for g in audit.GROUPS:
            for k in audit.NAMES:
                before = audit.prior.decide(self.prior, g, "both", k)[0]
                after = audit.retrospective(self.rows, self.prior, g, k)[0]
                self.assertIn(after, (k, "hold"))
                if before == k:
                    self.assertEqual(after, k)
                if min(audit.support(self.rows, g, k, "fullStreams")) < 3:
                    self.assertEqual(after, "hold")

    def test_published_counts(self):
        for groups, expected in ((audit.GROUPS[:3], (26724, 1488, 31, 22, 1, 4)),
                                 (audit.GROUPS[3:], (17820, 271, 3, 2, 0, 0))):
            tot = audit.Counter()
            for group in groups:
                for k in audit.NAMES:
                    tot.update(audit.totals(self.rows, group, k))
                    tot["before"] += audit.prior.decide(self.prior, group, "both", k)[0] == k
                    tot["after"] += audit.retrospective(self.rows, self.prior, group, k)[0] == k
            self.assertEqual(tuple(tot[x] for x in ("ticks", "isf", "projected", "durationOnly",
                                                     "before", "after")), expected)
