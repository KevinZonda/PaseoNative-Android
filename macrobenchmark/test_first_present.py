import tempfile
import unittest
from pathlib import Path

import pandas as pd

from first_present import first_present, save_waits


class FirstPresentTest(unittest.TestCase):
    def measure(self, rows):
        gesture = dict(
            start=100_000_000, end=300_000_000, direction="up",
            screen="tabP", run="pass1", glass=1, content="text", gesture="g1"
        )
        timeline = pd.DataFrame(rows, columns=["ts", "shown", "present_type"])
        return first_present(gesture, timeline)

    def test_long_wait_before_first_display_is_not_the_gap_between_frames(self):
        result = self.measure([
            (91_000_000, 641_000_000, "Late Present"),
            (140_000_000, 758_000_000, "Late Present"),
            (210_000_000, 806_000_000, "Late Present"),
            (150_000_000, 207_000_000, "Dropped Frame"),
            (300_000_000, 320_000_000, "On-time Present"),
        ])
        self.assertEqual(result["waitMs"], 658)
        self.assertEqual(result["lastInFlightMs"], 541)
        self.assertEqual(result["duringTouch"], 0)
        self.assertTrue(result["afterUp"])

    def test_single_frame_and_missing_frame_have_distinct_coverage(self):
        single = self.measure([
            (100_000_000, 133_000_000, "On-time Present"),
            (101_000_000, 133_000_000, "On-time Present"),
        ])
        missing = self.measure([
            (105_000_000, None, "Late Present"),
            (90_000_000, 117_000_000, "On-time Present"),
        ])
        self.assertEqual(single["duringTouch"], 1)
        self.assertIsNone(missing["waitMs"])
        self.assertIsNone(missing["afterUp"])
        with tempfile.TemporaryDirectory() as path:
            root = Path(path)
            save_waits(root, [missing, single])
            row = pd.read_csv(root / "first-present-runs.csv").iloc[0]
            self.assertEqual((row.gestures, row.matched, row.afterUp, row.p99), (2, 1, 0, 33))
            save_waits(root, [missing])
            self.assertTrue(pd.isna(pd.read_csv(root / "first-present-runs.csv").p95[0]))
