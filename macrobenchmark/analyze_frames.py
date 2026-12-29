"""Summarize frame_study.py outputs with pandas and optionally Perfetto's Python package."""

import json
import sys
from pathlib import Path

import numpy as np
import pandas as pd

root = Path(sys.argv[1])
for rejected in sorted(root.glob("*/*.rejected")):
    details = rejected.with_suffix(".failure")
    reason = (
        json.loads(details.read_text(encoding="utf8"))["reason"]
        if details.exists()
        else "unknown"
    )
    print(f"Rejected attempt ({reason}): {rejected}", file=sys.stderr)
frames, gestures, audit = [], [], []
cols = [
    "lost",
    "intended",
    "vsync",
    "total",
    "deadline",
    "input",
    "animation",
    "layout",
    "draw",
    "sync",
    "command",
    "swap",
    "gpu",
    "first",
]
K = ["run", "screen", "content", "glass", "direction"]
for path in sorted(root.glob("*/*.csv")):
    if not path.with_suffix(".json").exists():
        continue
    name, kind, glass = path.stem.split("-")
    run = path.parent.name
    rows = [r.split(",") for r in path.read_text().splitlines() if r]
    w, h, dpi, hz = next(r[2:] for r in rows if r[0] == "R")
    df = pd.DataFrame(
        [[int(v) for v in r[1:]] for r in rows if r[0] == "F"], columns=cols
    )
    touches = [list(map(int, r[1:])) for r in rows if r[0] == "T"]
    labels = json.loads(path.with_suffix(".json").read_text())
    if not labels or len(touches) != len(labels) * 2:
        raise ValueError(f"{path}: mismatch between gestures and touch events")
    for i, label in enumerate(labels):
        start, action, x, y = touches[2 * i]
        end, up, u, v = touches[2 * i + 1]
        if action != 0 or up != 1 or end <= start:
            raise ValueError(f"{path}: invalid or cancelled gesture {i}")
        until = min(
            end + 450_000_000,
            touches[2 * i + 2][0] if i + 1 < len(labels) else end + 450_000_000,
        )
        gesture = path.parent.name + "-" + path.stem + "-" + str(i)
        d = df[
            (df.vsync >= start)
            & (df.vsync < until)
            & (df["first"] == 0)
            & (df.deadline > 0)
            & (df.total > 0)
        ].copy()
        reason = ""
        if label == "setup":
            reason = "setup"
        elif label == "rail":
            reason = "rail"
        elif len(d) < 4:
            reason = "insufficient frames"
        meta = dict(
            zip(K, [run, name, kind, int(glass), label]),
            gesture=gesture,
            start=start,
            end=end,
            until=until,
        )
        audit.append(
            dict(
                **meta,
                frames=len(d),
                touchFrames=int((d.vsync < end).sum()),
                durationMs=(end - start) / 1e6,
                maxFrameMs=d.total.max() / 1e6,
                lost=d.lost.sum(),
                reason=reason,
                width=w,
                height=h,
                dpi=dpi,
                hz=hz,
                x=x,
                y=y,
                x2=u,
                y2=v,
            )
        )
        if reason in {"rail", "setup"}:
            continue
        gestures.append(meta)
        if d.empty:
            continue
        for k, val in meta.items():
            d[k] = val
        frames.append(d)
pd.DataFrame(audit).to_csv(root / "gestures.csv", index=False)
if not frames:
    raise SystemExit("No usable frames. Check rejected attempts and gestures.csv.")
df = pd.concat(frames, ignore_index=True)
df["delay"] = df.vsync - df.intended
df["over"] = df.total - df.deadline
df["ui"] = df.input + df.animation + df.layout + df.draw
df["textdraw"] = df.layout + df.draw
for c in cols[3:-1] + ["over", "delay", "ui", "textdraw"]:
    df[c] /= 1e6
df["touch"] = df.vsync < df.end
df["late"] = df.over > 0
df["slow"] = df.total >= 100
df["axis"] = np.where(df.direction.isin(["up", "down"]), "vertical", "panel")
df.to_csv(root / "frames.csv", index=False, float_format="%.4f")
df[df.late].sort_values("over", ascending=False).to_csv(
    root / "late.csv", index=False, float_format="%.4f"
)


def stats(d, keys, title):
    summary = []
    for k, g in d.groupby(keys):
        if not isinstance(k, tuple):
            k = (k,)
        row = dict(
            zip(keys, k),
            N=len(g),
            gestures=g.gesture.nunique(),
            lost=g.lost.sum(),
            miss=g.late.sum(),
            missPct=100 * g.late.mean(),
            over100ms=g.slow.sum(),
            maxMs=g.total.max(),
        )
        for c in ["total", "over", "ui", "textdraw", "gpu", "swap", "command", "delay"]:
            for pct, v in g[c].quantile([0.5, 0.95, 0.99]).items():
                row[c + str(round(pct * 100))] = v
        summary.append(row)
    out = pd.DataFrame(summary).round(2)
    out.to_csv(root / (title + ".csv"), index=False)
    return out


stats(df, K, "direction")
stats(df, ["run", "screen", "content", "glass", "axis"], "scenes")
stats(df, ["screen", "axis", "glass"], "layouts")
stats(df, ["run", "screen", "axis", "glass"], "run-layouts")
print(
    "Frames",
    len(df),
    "lost",
    df.lost.sum(),
    "gestures",
    len(gestures),
    "late",
    df.late.sum(),
    "gestures below 4 frames (inspect gestures.csv)",
    sum(row["reason"] == "insufficient frames" for row in audit),
)
if len(sys.argv) > 2:
    from perfetto.trace_processor import TraceProcessor
    from first_present import first_present, save_waits
    from move_present import MoveTrace, save_moves

    # DisplayFrame ends, not SurfaceFrame work completion, measure presentation.
    q = """select a.ts,d.ts+d.dur as shown,a.present_type,a.jank_type,a.jank_tag,a.layer_name,
    a.upid, a.surface_frame_token as token
    from actual_frame_timeline_slice a
    left join actual_frame_timeline_slice d on d.display_frame_token=a.display_frame_token
        and d.layer_name is null and d.dur>0
    where a.layer_name like '%com.kevinzonda.paseo.benchmark/com.kevinzonda.paseo.BenchmarkActivity#%'
     and a.layer_name not like '%Surface(%' and a.dur>0 order by a.ts"""
    # For multiple emulator boots, map each run directory to its own trace files.
    mapping = root / "trace-map.json"
    selected = json.loads(mapping.read_text()) if mapping.exists() else {}
    timelines = []
    move_traces = {}
    for trace in sys.argv[2:]:
        filename = Path(trace).name
        if filename in move_traces:
            raise ValueError(f"Use distinct trace filenames: {filename}")
        with TraceProcessor(trace=trace) as tp:
            layers = list(tp.query(q))
            move_traces[filename] = MoveTrace.read(tp, layers)
            timelines.extend(dict(vars(row), trace=filename) for row in layers)
    if not timelines:
        raise SystemExit("Trace has no benchmark frames. Check FrameTimeline coverage.")
    sf = pd.DataFrame(timelines)
    sf["shown"] = pd.to_numeric(sf.shown)
    sf["present_type"] = sf.present_type.fillna("")
    presented, coverage, waits = [], [], []
    for m in gestures:
        # Only pairs generated in the same active drag. No inter-swipe pauses or settling.
        timeline = sf[(sf.ts < m["end"]) & ((sf.ts >= m["start"]) | (sf.shown >= m["start"]))]
        if selected:
            timeline = timeline[timeline.trace.isin(selected[m["run"]])]
        waits.append(first_present(m, timeline))
        d = timeline[timeline.ts >= m["start"]]
        d = d.drop_duplicates(["ts", "layer_name"]).copy()
        dropped = d.present_type.str.contains("Dropped", na=False)
        matched = len(d)
        d = d[d.shown.notna() & ~dropped].sort_values("shown").drop_duplicates("shown")
        # A recreated surface must not be counted as one continuous stream.
        d["gap"] = d.groupby("layer_name").shown.diff() / 1e6
        coverage.append(
            dict(
                **m,
                matched=matched,
                dropped=int(dropped.sum()),
                shown=len(d),
                gaps=int(d.gap.count()),
            )
        )
        for k, v in m.items():
            d[k] = v
        presented.append(d)
    save_waits(root, waits)
    save_moves(root, gestures, move_traces, selected)
    coverage = pd.DataFrame(coverage)
    coverage.to_csv(root / "coverage.csv", index=False)
    print("Gestures without any present intervals", int((coverage.gaps == 0).sum()))
    s = pd.concat(presented, ignore_index=True)
    s["axis"] = np.where(s.direction.isin(["up", "down"]), "vertical", "panel")
    s.to_csv(root / "present.csv", index=False)
    s = s.dropna(subset=["gap"])
    print("Active present intervals", len(s))
    if s.empty:
        raise SystemExit(
            "No intervals matched. Inspect coverage.csv and trace-map.json."
        )

    def present_stats(keys, filename):
        o = s.groupby(keys).gap.agg(
            n="size",
            p50="median",
            p95=lambda a: a.quantile(0.95),
            p99=lambda a: a.quantile(0.99),
            above50=lambda a: 100 * (a > 50).mean(),
        )
        o.round(2).to_csv(root / filename)

    present_stats(["screen", "axis", "glass"], "present-summary.csv")
    present_stats(K, "present-direction.csv")
    present_stats(["run", "screen", "axis", "glass"], "present-runs.csv")
