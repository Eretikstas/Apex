from pathlib import Path
import unittest

from parity import cadence_review as audit
from parity import lower_review as low

ROOT = Path(__file__).resolve().parents[1] / "results"


class CadenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = audit.load(ROOT)

    def test_denominators(self):
        for step in audit.STEPS:
            c = audit.summary(self.rows, step)
            self.assertEqual(c["hit"] + c["wrong"] + c["held"], 32)
            self.assertEqual((c["controls"], c["reverts"], c["intermittent"]), (302, 128, 1792))
            self.assertEqual(c["ticks"], sum(audit.expected(step, s, i)
                                             for s in range(12, 20) for i in (0, 1)))
            self.assertLessEqual(c["ticks"], 8 * 24 * 360 // step)

    def test_all_five_minute_records(self):
        old = audit.prior.parse("".join((ROOT / f"ranges-{i}-689aa356.txt").read_text()
                                        for i in (3, 4)), series=range(12, 20))
        for s in range(12, 20):
            for name in audit.prior.LABELS:
                for a, b in zip(self.rows[5, s, name], old[s, "both", name]):
                    self.assertEqual((a.ticks, a.changed, a.short, a.projected),
                                     (b.ticks, b.changed, b.visible, b.streams))
                    self.assertLessEqual(a.fits, b.fits)

    def test_lower_history(self):
        for step, filename in ((3, "three"), (5, "lower")):
            old = low.parse((ROOT / f"{filename}-689aa356.txt").read_text(), step)
            for s in range(12, 20):
                for name in low.NAMES:
                    for side in (0, 1):
                        r = self.rows[step, s, name][side]
                        b = old[s, name, side, "kept"]
                        self.assertEqual((r.ticks, r.changed, r.short, r.full, r.projected, r.extended),
                                         (b["ticks"], b["isf"], b["projected"], b["projected"] +
                                          b["durationOnly"] + b["rateOnly"], b["shortStreams"], b["fullStreams"]))

    def test_new_contexts_are_exercised(self):
        for (step, s, label), pair in self.rows.items():
            if label in ("activity", "offset", "drift", "carbs", "basal", "iob"):
                self.assertGreater(sum(b.full for b in pair), 0, (step, s, label))

    def test_missing_duplicate_or_mixed_step(self):
        raw = (ROOT / "cadence-3-689aa356.txt").read_text()
        first, rest = raw.split("\n", 1)
        for text in (rest, raw + first, "2" + raw[1:], first + ",fake\n" + rest):
            with self.assertRaises(ValueError):
                audit.parse(text, [3])

    def test_control_rejections(self):
        for step in audit.STEPS:
            for full in (False, True):
                c = audit.summary(self.rows, step, full)
                self.assertEqual((c["false"], c["wrong"]), (0, 0), (step, c))

    def test_schedules(self):
        from parity.cadence_switch import stress, cross_context
        c = stress(self.rows)
        self.assertEqual((c["schedules"], c["single"], c["controls"]), (620, 19840, 187240))
        self.assertEqual(c["hit"] + c["held"], c["single"])
        self.assertEqual(c["false"] + c["wrong"], 0)
        changed = cross_context(self.rows)
        for step in audit.STEPS:
            self.assertEqual(changed[step, "tests"], 2688)
            self.assertEqual(changed[step, "false"], 0)

    def test_support_diagnostic(self):
        from parity.cadence_table import cases
        table = list(cases(self.rows))
        self.assertEqual(len(table), 160)
        low = [r for r in table if r[0] == 3 and r[1] == 12 and r[3] == "LOWER-"]
        self.assertEqual(low[0][4:7], [3, 3, "LOWER-"])
        for m in audit.STEPS:
            c = audit.summary(self.rows, m)
            edge = [r for r in table if r[0] == m and r[3] == r[6] and min(r[4:6]) == 3]
            self.assertEqual(len(edge), c["at_threshold"])
