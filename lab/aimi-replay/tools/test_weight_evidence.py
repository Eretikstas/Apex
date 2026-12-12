"""Regression tests for the synthetic weight screen."""
from unittest import TestCase

from weight_evidence import SETTINGS, identify, predictions_for_pair, restoration, signature


class WeightEvidenceTest(TestCase):
    def setUp(self):
        self.target = ("planted", "PP", "up")
        self.rival = ("negative", "UNLOG_30", "")
        self.first = {self.target: (1,), self.rival: (9,)}
        self.second = {self.target: (2,), self.rival: (10,)}

    def test_requires_consensus_and_separation(self):
        self.assertEqual(self.target, identify((1,), [self.first, self.second]))
        self.assertIsNone(identify((1,), [self.first]))
        self.assertIsNone(identify((5,), [self.first, self.second]))
        self.assertIsNone(identify((5.5,), [self.first, self.second]))
        self.assertIsNone(identify((10,), [self.first, self.second]))
        self.assertIsNone(identify((-20,), [self.first, self.second]))

    def test_excludes_entire_query_seed(self):
        counts = {key: (20, 2, "withheld") for key in SETTINGS}
        vector = signature(counts)
        rival = tuple(x + 1 for x in vector)
        library = {1: {self.target: rival, self.rival: vector},
                   2: {self.target: vector, self.rival: rival},
                   3: {self.target: vector, self.rival: rival}}
        trace = {0: counts, 1: counts}
        self.assertEqual((self.target, self.target), predictions_for_pair(1, 1, trace, library))
        self.assertEqual((None, None), predictions_for_pair(1, 2, trace, library))

    def test_no_command_data(self):
        counts = {key: (10, 0, "withheld") for key in SETTINGS}
        self.assertIsNone(signature(counts))
        self.assertIsNone(identify(None, [self.first, self.second]))

    def test_each_safety_measure_can_veto(self):
        sensor = [10, 2, 5, 30, 20, 10]
        body = [8064, 100, 10, 200, 15, 3, 100]
        better_sensor = [9, 1, 4, 30, 19, 10]
        better_body = [8064, 90, 8, 180, 14, 2, 80]
        self.assertTrue(restoration(sensor, better_sensor, body, better_body))
        self.assertFalse(restoration(sensor, sensor, body, better_body))
        self.assertFalse(restoration(sensor, better_sensor, body, body))
        for index in (0, 1, 2, 4):
            worse = better_sensor.copy()
            worse[index] = sensor[index] + 1
            self.assertFalse(restoration(sensor, worse, body, better_body))
        for index in range(1, len(body)):
            worse = better_body.copy()
            worse[index] = body[index] + 1
            self.assertFalse(restoration(sensor, better_sensor, body, worse))
