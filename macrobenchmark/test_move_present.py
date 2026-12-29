import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

import pandas as pd

from move_present import MoveTrace, save_moves
from render_waits import read_render, render_times


class MovePresentationTest(unittest.TestCase):
    def setUp(self):
        self.g = dict(
            start=100_000_000, end=300_000_000, until=400_000_000, direction="up",
            screen="tabP", run="pass1", glass=1, content="text", gesture="g1",
        )
        self.t = MoveTrace()
        self.t.inputs[42] = [
            ("DOWN", 100_500_000, 102_000_000, 1_000_000),
            ("MOVE", 130_000_000, 180_000_000, 2_000_000),
            ("MOVE", 161_000_000, 190_000_000, 1_000_000),
            ("UP", 300_000_000, 305_000_000, 500_000),
        ]
        self.t.waits[42] = [(115_000_000, 140_000_000), (142_000_000, 150_000_000)]
        self.t.draws[42] = [
            (181_000_000, 280_000_000, 1),  # first MOVE is still in progress
            (200_000_000, 340_000_000, 2),
        ]

    def test_exact_draw_and_wait_overlap(self):
        record = self.t.match(self.g)
        self.assertEqual(record["token"], 2)
        self.assertEqual(record["moveDispatchMs"], 50)
        self.assertEqual(record["postAndWaitMs"], 18)
        self.assertEqual(record["drawWaitMs"], 18)
        self.assertEqual(record["downToShowMs"], 240)
        self.assertEqual(record["moveToShowMs"], 160)
        self.assertTrue(record["afterUp"])

    def test_semantics_overlap_is_local_to_dispatch_and_process(self):
        self.assertIsNone(self.t.match(self.g)["moveSemanticsMs"])
        self.t.semantics[99] = [(130_000_000, 180_000_000)]
        self.t.semantics[42] = [(180_000_000, 185_000_000)]
        self.assertEqual(self.t.match(self.g)["moveSemanticsMs"], 0)
        self.t.semantics[42] = [
            (120_000_000, 140_000_000), (125_000_000, 135_000_000),
            (160_000_000, 200_000_000),
        ]
        self.assertEqual(self.t.match(self.g)["moveSemanticsMs"], 30)

    def test_no_matching_across_process_swipe_or_cancel(self):
        self.t.draws[99] = self.t.draws.pop(42)
        self.t.draws[42] = [(self.g["until"], 450_000_000, 3)]
        self.assertEqual(self.t.match(self.g)["reason"], "no presented draw")
        del self.t.inputs[42][1:3]
        self.assertEqual(self.t.match(self.g)["reason"], "no MOVE")
        self.t.inputs[42].insert(1, ("CANCEL", 200_000_000, 201_000_000, 100))
        self.assertIsNone(self.t.match(self.g))

    def test_dropped_unmatched_and_wrong_process_tokens(self):
        def layer(pid, token, shown, present="Late Present"):
            return SimpleNamespace(upid=pid, token=token, shown=shown, present_type=present)

        draws = [
            SimpleNamespace(upid=42, ts=token * 1000, frame=f"Choreographer#doFrame {token}")
            for token in range(1, 5)
        ]
        layers = [
            layer(42, 1, 9000, "Dropped Frame"), layer(42, 2, None),
            layer(43, 3, 9000), layer(42, 4, 12000),
        ]
        markers = [SimpleNamespace(upid=42, name="PaseoScroll 100", frame="Choreographer#doFrame 4")]
        check = SimpleNamespace(upid=42, name="Compose:semantics:checkForSemanticsChanges", ts=1, dur=3)
        queries = iter([[], [check], markers, draws])
        trace = MoveTrace.read(SimpleNamespace(query=lambda sql: next(queries)), layers)
        self.assertEqual(trace.semantics[42], [(1, 4)])
        self.assertEqual(trace.draws[42], [(4000, 12000, 4)])
        self.assertEqual(trace.moved, {(42, 100_000_000, 4)})

    def test_scroll_requires_presented_marker_for_same_gesture_and_process(self):
        self.t.draws[42].append((250_000_000, 360_000_000, 3))
        self.t.moved.update({(99, self.g["start"], 2), (42, 0, 2), (42, self.g["start"], 9)})
        self.assertNotIn("downToScrollMs", self.t.match(self.g))
        self.t.moved.add((42, self.g["start"], 3))
        record = self.t.match(self.g)
        self.assertEqual(record["token"], 2)
        self.assertEqual(record["scrollToken"], 3)
        self.assertEqual(record["downToScrollMs"], 260)
        self.assertTrue(record["scrollAfterUp"])
        self.assertNotIn("downToScrollMs", self.t.match(dict(self.g, direction="left")))
        self.assertNotIn("downToScrollMs", self.t.match(dict(self.g, until=250_000_000)))

    def test_scroll_phases_follow_position_change_and_clip_waits(self):
        self.t.draws[42].append((250_000_000, 360_000_000, 3))
        self.t.moved.add((42, self.g["start"], 3))
        self.t.waits[42].extend([
            (90_000_000, 120_000_000), (355_000_000, 370_000_000),
        ])
        self.t.render[42, 3] = dict(start=270_000_000, end=330_000_000)
        row = self.t.match(self.g)
        parts = [row[field] for field in (
            "downToMoveMs", "moveDispatchMs", "moveHandlingMs", "scrollDrawWaitMs",
            "scrollDrawToRenderMs", "scrollRenderMs", "scrollRenderToShowMs",
        )]
        self.assertEqual(parts, [30, 50, 2, 68, 20, 60, 30])
        self.assertEqual(sum(parts), row["downToScrollMs"])
        self.assertEqual(row["scrollPostAndWaitMs"], 53)
        for invalid in (None, dict(start=230_000_000, end=270_000_000),
                        dict(start=270_000_000, end=361_000_000)):
            self.t.render[42, 3] = invalid
            row = self.t.match(self.g)
            self.assertNotIn("scrollRenderMs", row)
            self.assertEqual(row["downToScrollMs"], 260)

    def test_missing_and_ambiguous_traces_are_not_zero_latency(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            traces = {"a": self.t, "b": self.t}
            save_moves(root, [self.g], traces, {})
            summary = pd.read_csv(root / "move-present-runs.csv").iloc[0]
            self.assertEqual(summary.matched, 0)
            self.assertTrue(pd.isna(summary.downToShowMsP99))
            traces["empty"] = MoveTrace()
            save_moves(root, [self.g], traces, {"pass1": ["empty"]})
            self.assertEqual(pd.read_csv(root / "move-present.csv").reason[0], "no input pair")
            save_moves(root, [self.g], traces, {"pass1": ["b"]})
            row = pd.read_csv(root / "move-present.csv").iloc[0]
            self.assertEqual((row.trace, row.downToShowMs), ("b", 240))

    def test_render_tokens_and_nested_waits(self):
        def span(name, start, duration, pid=1):
            return SimpleNamespace(
                upid=pid, utid=pid + 10, name=name, ts=start * 1_000_000, dur=duration * 1_000_000
            )

        rows = [
            span("DrawFrames 93", 100, 42),
            span("DrawFrames 93", 102, 5, pid=2),
            span("queueBuffer", 110, 20),
            span("queueBuffer", 115, 4),
            span("QueueSubmit", 130, 2),
            span("QueueSubmit", 136, 4),
            span("dequeueBuffer", 145, 10),
        ]
        frames = read_render(SimpleNamespace(query=lambda sql: rows), "1,2")
        waits = [(90_000_000, 105_000_000)]
        result = render_times(frames[1, 93], waits, 80_000_000, 150_000_000)
        self.assertEqual(result["drawFramesMs"], 42)
        self.assertEqual(result["postAndWaitOverlapMs"], 5)
        self.assertEqual(result["queueBufferMs"], 20)
        self.assertEqual(result["QueueSubmitMs"], 6)
        self.assertIsNone(result["dequeueBufferMs"])
        rows.append(span("DrawFrames 93", 155, 10))
        self.assertIsNone(read_render(SimpleNamespace(query=lambda sql: rows), "1,2")[1, 93])
