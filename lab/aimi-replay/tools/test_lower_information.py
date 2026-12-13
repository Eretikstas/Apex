from pathlib import Path
import unittest

from parity import information_table as t
from parity import marker_review as marker

a = t.a
ROOT = Path(__file__).resolve().parents[1] / "results"


class InformationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = a.parse((ROOT / "information-f47d58ba.txt").read_text())
        cls.markers = marker.parse((ROOT / "marker-f47d58ba.txt").read_text())

    def test_replication(self):
        from parity.current_review import parse
        normal,rare = parse((ROOT / "current-f47d58ba.txt").read_text())
        for key,pair in {**normal,**rare}.items():
            if key[-1] in a.LABELS:
                for old,new in zip(pair,self.rows[(0,)+key]):
                    self.assertEqual((old.ticks,old.changed,old.full,old.extended),
                                     (new.ticks,new.changed,new.visible,new.streams))
                    self.assertTrue(old.fits <= new.fits)

    def test_matched_panels(self):
        for m in a.c.STEPS:
            for ids in t.COMPARISONS:
                stats = a.report(self.rows,m,ids)
                self.assertEqual(stats["wrong"]+stats["static"],0)
        for d in (2,4):
            self.assertEqual(a.report(self.rows,3,(d,))["LOWER"],3)
            self.assertEqual(a.report(self.rows,3,(d,))["PP"],4)

    def test_no_recount(self):
        with self.assertRaises(ValueError):
            a.signature(self.rows,3,a.c.GROUPS[0],(2,2),("PP+","PP+"))
        with self.assertRaises(ValueError):
            a.parse((ROOT / "information-f47d58ba.txt").read_text().split("\n",1)[1])

    def test_hidden_changes_are_not_ruled_out(self):
        for d in (2,4):
            for g in a.c.GROUPS:
                for k in a.ARMS[:2]:
                    _,aliases,status = t.diagnostics(self.rows,3,g,(d,),k)
                    if aliases is not None:
                        self.assertGreater(aliases,0)
                        self.assertIn("смешанным",status)

    def test_marker_grid(self):
        for m in a.c.STEPS:
            stats = marker.summary(self.markers,m)
            self.assertEqual(stats["wrong"]+stats["invalid_pass"],0)
            self.assertEqual(stats["single"]+stats["pair"]+stats["other"]+stats["held"],258)

    def test_missing_and_discordant_marker(self):
        g = a.c.GROUPS[0]
        record = {s:self.markers[3,s,"LOWER+"] for s in g}
        self.assertEqual(marker.channel(record),"LOWER+")
        record[g[1]] = self.markers[3,g[1],"LOWER-"]
        self.assertEqual(marker.channel(record),"hold")
        del record[g[1]]
        self.assertEqual(marker.channel(record),"hold")

    def test_factor_cannot_exclude_pp(self):
        for m in a.c.STEPS:
            for s in range(12,20):
                for k in a.ARMS[:2]:
                    for other in a.ARMS[2:]:
                        self.assertEqual(self.markers[m,s,k],self.markers[m,s,other+"/"+k])
