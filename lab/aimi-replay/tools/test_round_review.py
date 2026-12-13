from collections import Counter
from copy import deepcopy
from pathlib import Path
from unittest import TestCase

from round_review import ep, matrix, parse, read_follow, validate


class RoundReviewTest(TestCase):
    def setUp(self):
        self.strict = """AIMI audit WEVENT v1 total=1 uncovered=1
AIMI audit WCONTEXT totals seen=16128 started=1 censored=1 stop-shadow-command-mismatch=1 skip-no-effect=16127
AIMI audit WCONTEXT PP aftermeal censored=1"""
        self.follow = """AIMI audit WROUND v1 checked=1 blocked-exact=1 exactStops=1
AIMI audit WFOLLOW v1 total=1 PP-count=1 PP-context=1 PP-filter=1
AIMI audit WFOLLOW totals seen=16128 started=1 complete=1 skip-no-effect=16127 trend-miss=1 context-hit=1
AIMI audit WFOLLOW group PP complete=1 low=1 trend-miss=1 context-hit=1"""
        self.before = parse(self.strict)
        self.counts, section = read_follow(self.follow)
        self.after = parse(section)

    def test_only_audit_token_differs(self):
        root = Path(__file__).resolve().parents[1] / "results"
        old, new = list(ep.matrix(root)), list(matrix(root))
        self.assertEqual(len(new), 20)
        self.assertEqual(new[0][-1], new[1][-1] + ["WROUND"])
        self.assertEqual(new[-1], old[-1])
        actual = [r for r in new if "WROUND" in r[-1]]
        for a, b in zip(old[2:-1], actual, strict=True):
            self.assertEqual(a[:4], b[:4])
            self.assertEqual(a[-1]+["WROUND"], b[-1])

    def test_valid_gain_or_later_interruption(self):
        validate(self.counts, self.before, self.after)
        interrupted = parse(self.strict.replace("shadow-command-mismatch", "meal-entry"))
        validate(self.counts, self.before, interrupted)

    def test_no_credit_for_only_command_equality(self):
        for key in ("commandsOnly", "different", "effectChanged"):
            counts = Counter({"checked": 1, "blocked-"+key: 1, "otherStops": 1})
            with self.assertRaises(ValueError):
                validate(counts, self.before, self.after)

    def test_reject_incomplete_or_duplicate_record(self):
        for raw in (self.follow.split("\n", 1)[1], self.follow+"\n"+self.follow,
                    self.follow+"\nAIMI audit WFOLLOW other"):
            with self.assertRaises(ValueError):
                read_follow(raw)

    def test_no_new_starts_or_lost_hits(self):
        altered = deepcopy(self.after)
        altered[0]["started"] += 1
        with self.assertRaises(ValueError):
            validate(self.counts, self.before, altered)
        altered = deepcopy(self.after)
        altered[1]["PP"]["context-hit"] = 0
        with self.assertRaises(ValueError):
            validate(Counter({"checked": 1, "accepted-exact": 1}), self.after, altered)

    def test_legacy_guard_still_applies(self):
        with self.assertRaises(ValueError):
            validate(self.counts, self.before, parse(self.strict.replace("PP", "DURA")))
        with self.assertRaises(ValueError):
            validate(self.counts + Counter(garbage=1), self.before, self.after)
