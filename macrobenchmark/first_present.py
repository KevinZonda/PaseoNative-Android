"""Presentation timing for individual swipes. All input timestamps are ns."""

import pandas as pd


def first_present(gesture, timeline):
    """Match during-touch starts and separately flag frames already in flight."""
    start, end = gesture["start"], gesture["end"]
    # Exclude unrelated timestamps before matching strings on long traces.
    candidates = timeline[(timeline.shown >= start) & (timeline.ts < end)]
    valid = candidates[
        (candidates.shown >= candidates.ts)
        & ~candidates.present_type.str.contains("Dropped", na=False)
    ]
    shown = valid.loc[valid.ts >= start, "shown"].drop_duplicates()
    previous = valid.loc[valid.ts < start, "shown"]
    first = int(shown.min()) if len(shown) else None
    return dict(
        **gesture,
        firstShownNs=first,
        waitMs=None if first is None else (first - start) / 1e6,
        afterUp=None if first is None else first >= end,
        duringTouch=int((shown < end).sum()),
        inFlightAtDown=len(previous),
        lastInFlightMs=None if previous.empty else (previous.max() - start) / 1e6,
    )


def save_waits(root, records):
    df = pd.DataFrame(records)
    df["firstShownNs"] = pd.array([r["firstShownNs"] for r in records], dtype="Int64")
    df["waitMs"] = pd.to_numeric(df.waitMs)
    df["axis"] = df.direction.map(
        {"up": "vertical", "down": "vertical", "left": "panel", "right": "panel"}
    )
    df.to_csv(root / "first-present.csv", index=False)
    summary = df.groupby(["run", "screen", "content", "axis", "glass"]).agg(
        gestures=("gesture", "size"),
        matched=("waitMs", "count"),
        afterUp=("afterUp", lambda s: s.eq(True).sum()),
        p50=("waitMs", "median"),
        p95=("waitMs", lambda s: s.quantile(0.95)),
        p99=("waitMs", lambda s: s.quantile(0.99)),
        maxMs=("waitMs", "max"),
    )
    summary.round(2).to_csv(root / "first-present-runs.csv")
    print(
        "First present: missing", int(df.waitMs.isna().sum()),
        "after release", int(df.afterUp.eq(True).sum()),
        "max ms", round(df.waitMs.max(), 2),
    )
