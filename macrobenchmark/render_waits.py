"""RenderThread and main-thread wall times for the actual MOVE display token."""

import re
from collections import defaultdict

import pandas as pd


def union_ms(spans):
    """Sum disjoint time, counting nested queueBuffer slices only once."""
    if not spans:
        return None
    previous = 0
    total = 0
    for begin, end in sorted(spans):
        total += max(0, end - max(begin, previous))
        previous = max(previous, end)
    return total / 1e6


def read_render(tp, ids):
    # Use trace-local process IDs to avoid crossing relaunches and PID reuse.
    slices = tp.query(f"""
        select t.upid, t.utid, s.ts, s.dur, s.name
        from slice s join thread_track tt on tt.id=s.track_id join thread t using(utid)
        where t.upid in ({ids}) and t.name='RenderThread' and s.dur>=0
        and (s.name glob 'DrawFrames *' or s.name glob 'dequeueBuffer*'
            or s.name glob 'queueBuffer*' or s.name='QueueSubmit')
        order by s.ts, s.depth""")
    frames = {}
    latest = {}
    for s in slices:
        frame = re.fullmatch(r"DrawFrames (\d+)", s.name)
        if frame:
            key = (s.upid, int(frame[1]))
            if key in frames:
                # More than one surface used the token. Do not guess the target.
                frames[key] = None
            else:
                frames[key] = dict(start=s.ts, end=s.ts + s.dur, spans=defaultdict(list))
            latest[s.utid] = frames[key]
            continue
        current = latest.get(s.utid)
        if current and s.ts + s.dur <= current["end"]:
            current["spans"][s.name.split()[0]].append((s.ts, s.ts + s.dur))
    return frames


def render_times(frame, waits, draw, shown):
    result = {}
    if not frame or not draw <= frame["start"] <= shown:
        return result
    start, end = frame["start"], frame["end"]
    result["drawFramesMs"] = (end - start) / 1e6
    # Only the part of postAndWait occurring in this draw's RT window.
    result["postAndWaitOverlapMs"] = union_ms([
        (max(start, a), min(end, b)) for a, b in waits if a < end and b > start
    ])
    for name in ("dequeueBuffer", "queueBuffer", "QueueSubmit"):
        result[name + "Ms"] = union_ms(frame["spans"].get(name))
    return result


FIELDS = ["drawFramesMs", "postAndWaitOverlapMs", "dequeueBufferMs", "queueBufferMs", "QueueSubmitMs"]


def save_render(root, df):
    groups = ["run", "screen", "content", "axis", "glass"]
    df = df.reindex(columns=[*groups, "direction", "gesture", "trace", "token", *FIELDS]).copy()
    df[FIELDS] = df[FIELDS].astype(float)
    df.to_csv(root / "move-render.csv", index=False)
    summary = []
    for keys, rows in df.groupby(groups):
        for field in FIELDS:
            durations = rows[field].dropna()
            summary.append(dict(
                **dict(zip(groups, keys)),
                metric=field, gestures=len(rows), matched=len(durations),
                p50=durations.quantile(.50), p95=durations.quantile(.95),
                p99=durations.quantile(.99), maxMs=durations.max(),
            ))
    pd.DataFrame(summary).round(3).to_csv(root / "move-render-runs.csv", index=False)
    print("MOVE RenderThread: matched", df.drawFramesMs.count(), "/", len(df))
