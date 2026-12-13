from pathlib import Path
import unittest

from parity import current_review as audit

ROOT = Path(__file__).resolve().parents[1] / "results"
c = audit.c


def load(name):
    return (ROOT / f"{name}-f47d58ba.txt").read_text()


class CurrentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows, cls.rare = audit.parse(load("current"))
        cls.clamped, cls.crare = audit.parse(load("clamp"))

    def test_strict_grid(self):
        for m in c.STEPS:
            original = c.summary(self.rows, m)
            self.assertEqual(original["wrong"] + original["false"], 0)
            self.assertEqual(original["hit"] + original["held"], 32)
            self.assertEqual(original["controls"] + original["reverts"] + original["intermittent"], 2222)

    def test_clamp_abstains(self):
        for m in c.STEPS:
            stats = c.summary(self.clamped, m)
            self.assertEqual(stats["held"], 32)
            self.assertEqual(stats["false"], 0)
            self.assertFalse(any(audit.mixed(self.clamped, self.crare, m)[k] for k in c.WEIGHTS))

    def test_rare_is_not_identifiable(self):
        for m in c.STEPS:
            totals = audit.mixed(self.rows, self.rare, m)
            self.assertEqual(sum(totals[k] for k in c.WEIGHTS), totals["same_hit"])
            self.assertGreater(totals["same_hit"], 0)
        totals = audit.mixed(self.rows, self.rare, 3)
        self.assertEqual((totals["PP"],totals["LOWER"]), (16,6))

    def test_missing_and_duplicate(self):
        lines = load("current").splitlines()
        for bad in (lines[:-1], lines + lines[-1:]):
            with self.assertRaises(ValueError):
                audit.parse("\n".join(bad))

    def test_journal(self):
        seen = set()
        for line in load("journal").splitlines():
            m, s, n, pair, stale, *items = line.split()
            m, s = int(m), int(s)
            self.assertNotIn((m,s), seen)
            seen.add((m,s))
            self.assertEqual(int(n), 360//m * 20 * 24)
            self.assertEqual((pair, stale), ("32", "32"))
            counts = {k:int(v) for k,v in (item.split("=") for item in items)}
            self.assertEqual(set(counts), c.prior.SINGLES)
            self.assertTrue(all(0 <= v <= 24 for v in counts.values()))
            for label, count in counts.items():
                self.assertGreaterEqual(count, sum(b.extended for b in self.rows[m,s,label]))
        self.assertEqual(seen, {(m,s) for m in c.STEPS for s in range(12,20)})
