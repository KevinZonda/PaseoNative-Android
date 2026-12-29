"""Match first delivered MOVE to a subsequent draw and its actual presentation."""

import re
from collections import defaultdict

import pandas as pd
from render_waits import FIELDS, read_render, render_times, save_render, union_ms


SCROLL_PHASES = (
    "downToMoveMs", "scrollDrawWaitMs", "scrollDrawToRenderMs",
    "scrollRenderMs", "scrollRenderToShowMs", "scrollPostAndWaitMs",
)


def overlap_ms(spans, start, end):
    return union_ms([
        (max(a, start), min(b, end)) for a, b in spans if a < end and b > start
    ]) or 0.0


class MoveTrace:
    """Keep process and frame tokens local to a single Perfetto session."""

    def __init__(self):
        self.inputs = defaultdict(list)
        self.draws = defaultdict(list)
        self.moved = set()
        self.waits = defaultdict(list)
        self.semantics = defaultdict(list)
        self.render = {}

    @classmethod
    def read(cls, tp, layers):
        trace = cls()
        # The process name sometimes still says zygote64 at launch. Use the
        # layer's process identity and its main thread rather than a name.
        processes = {row.upid for row in layers if row.upid is not None}
        if not processes:
            return trace
        ids = ",".join(str(int(pid)) for pid in processes)
        trace.render = read_render(tp, ids)
        main = f"""from slice s join thread_track tt on tt.id=s.track_id
            join thread t using(utid) join process p using(upid)
            where t.tid=p.pid and p.upid in ({ids}) and s.dur>=0"""
        events = tp.query(f"""
            select p.upid, s.ts, s.dur, s.name,
                   (select name from slice where id=s.parent_id) as parent
            {main} and (s.name glob 'deliverInputEvent*' or s.name='postAndWait'
                or s.name='Compose:semantics:checkForSemanticsChanges')
            order by s.ts""")
        for e in events:
            if e.name == "postAndWait":
                trace.waits[e.upid].append((e.ts, e.ts + e.dur))
                continue
            if e.name == "Compose:semantics:checkForSemanticsChanges":
                trace.semantics[e.upid].append((e.ts, e.ts + e.dur))
                continue
            action = re.match(r"dispatchInputEvent MotionEvent (\w+)", e.parent or "")
            time = re.search(r"eventTimeNano=(\d+)", e.name)
            if action and time:
                trace.inputs[e.upid].append((action[1], int(time[1]), e.ts, e.dur))

        shown = {}
        for row in layers:
            if row.shown is not None and "Dropped" not in (row.present_type or ""):
                shown[row.upid, row.token] = row.shown
        # The recorder marks pre-draw when the list has moved relative to DOWN.
        # Match the marker to the exact doFrame, never just a nearby timestamp.
        positions = tp.query(f"""
            select p.upid, s.name, (select name from ancestor_slice(s.id)
                where name glob 'Choreographer#doFrame [0-9]*' limit 1) as frame
            {main} and s.name glob 'PaseoScroll *'""")
        for marker in positions:
            frame = re.fullmatch(r"Choreographer#doFrame (\d+)", marker.frame or "")
            down = re.fullmatch(r"PaseoScroll (\d+)", marker.name)
            if frame and down:
                trace.moved.add((marker.upid, int(down[1]) * 1_000_000, int(frame[1])))

        draws = tp.query(f"""
            select p.upid, s.ts, (select name from ancestor_slice(s.id)
                where name glob 'Choreographer#doFrame [0-9]*' limit 1) as frame
            {main} and s.name glob 'draw-VRI[[]BenchmarkActivity]*' order by s.ts""")
        for draw in draws:
            match = re.fullmatch(r"Choreographer#doFrame (\d+)", draw.frame or "")
            if match:
                token = int(match[1])
                timestamp = shown.get((draw.upid, token))
                if timestamp is not None and timestamp >= draw.ts:
                    trace.draws[draw.upid].append((draw.ts, timestamp, token))
        return trace

    def match(self, gesture):
        # FrameRecorder uses eventTime in whole ms. Require both endpoints
        # from one gesture, never borrowing a draw from the next swipe.
        start, end = gesture["start"], gesture["end"]
        for pid, events in self.inputs.items():
            down = None
            move = None
            for action, time, ts, dur in events:
                stamp = time // 1_000_000 * 1_000_000
                if action == "DOWN":
                    down = ts if stamp == start else None
                    move = None
                elif action == "CANCEL":
                    down = None
                elif down is not None and action == "MOVE" and move is None:
                    move = time, ts, dur
                elif action == "UP":
                    if down is not None and stamp == end:
                        return self.timing(gesture, pid, move)
                    down = None
        return None

    def timing(self, gesture, pid, move):
        if move is None:
            return {"reason": "no MOVE"}
        event, delivery, duration = move
        finished = delivery + duration
        if not (gesture["start"] <= event <= delivery and event < gesture["end"] + 1_000_000):
            return {"reason": "inconsistent input clock"}
        result = dict(
            moveDispatchMs=(delivery - event) / 1e6,
            postAndWaitMs=overlap_ms(self.waits[pid], event, delivery),
            # Missing Compose tracing is not evidence of zero work.
            moveSemanticsMs=overlap_ms(self.semantics[pid], event, delivery)
            if self.semantics[pid] else None,
            moveHandlingMs=duration / 1e6,
        )
        if gesture["direction"] in ("up", "down"):
            for draw, shown, token in self.draws[pid]:
                if (finished <= draw < gesture["until"]
                        and (pid, gesture["start"], token) in self.moved):
                    result.update(
                        scrollToken=token,
                        downToScrollMs=(shown - gesture["start"]) / 1e6,
                        scrollAfterUp=shown >= gesture["end"],
                        downToMoveMs=(event - gesture["start"]) / 1e6,
                        scrollDrawWaitMs=(draw - finished) / 1e6,
                        scrollPostAndWaitMs=overlap_ms(self.waits[pid], gesture["start"], shown),
                    )
                    # The first MOVE can produce a frame before the list moves.
                    # Only split the actual scroll frame at unambiguous boundaries.
                    frame = self.render.get((pid, token))
                    if frame and draw <= frame["start"] <= frame["end"] <= shown:
                        result.update(
                            scrollDrawToRenderMs=(frame["start"] - draw) / 1e6,
                            scrollRenderMs=(frame["end"] - frame["start"]) / 1e6,
                            scrollRenderToShowMs=(shown - frame["end"]) / 1e6,
                        )
                    break
        for draw, shown, token in self.draws[pid]:
            if finished <= draw < gesture["until"]:
                return dict(
                    **result,
                    **render_times(self.render.get((pid, token)), self.waits[pid], draw, shown),
                    token=token,
                    drawWaitMs=(draw - finished) / 1e6,
                    moveToShowMs=(shown - delivery) / 1e6,
                    downToShowMs=(shown - gesture["start"]) / 1e6,
                    afterUp=shown >= gesture["end"],
                    reason="",
                )
        return dict(**result, reason="no presented draw")


def save_moves(root, gestures, traces, selected):
    records = []
    for g in gestures:
        names = selected[g["run"]] if selected else traces.keys()
        matches = []
        for name in names:
            result = traces[name].match(g)
            if result is not None:
                matches.append(dict(trace=name, **result))
        if len(matches) == 1:
            result = matches[0]
        else:
            result = {"reason": "ambiguous trace" if matches else "no input pair"}
        records.append(dict(**g, **result))
    df = pd.DataFrame(records)
    for field in ("trace", "token", "moveDispatchMs", "postAndWaitMs", "moveHandlingMs",
                  "drawWaitMs", "moveToShowMs", "downToShowMs", "afterUp",
                  "scrollToken", "downToScrollMs", "scrollAfterUp", "moveSemanticsMs", *SCROLL_PHASES):
        if field not in df:
            df[field] = None
    df["axis"] = df.direction.map(
        {"up": "vertical", "down": "vertical", "left": "panel", "right": "panel"}
    )
    save_render(root, df)
    df.drop(columns=FIELDS, errors="ignore").to_csv(root / "move-present.csv", index=False)
    timings = ("moveToShowMs", "downToShowMs", "downToScrollMs", "moveSemanticsMs", *SCROLL_PHASES)
    df = df.astype({col: float for col in timings})
    groups = df.groupby(["run", "screen", "content", "axis", "glass"])
    summary = groups.agg(gestures=("gesture", "size"), matched=("downToShowMs", "count"))
    summary["scrollMatched"] = groups.downToScrollMs.count()
    summary["scrollRenderMatched"] = groups.scrollRenderMs.count()
    summary["semanticsMatched"] = groups.moveSemanticsMs.count()
    for col in timings:
        for pct in (50, 95, 99):
            summary[f"{col}P{pct}"] = groups[col].quantile(pct / 100)
    summary.round(2).to_csv(root / "move-present-runs.csv")
    print("MOVE to display: matched", df.downToShowMs.count(), "/", len(df))
