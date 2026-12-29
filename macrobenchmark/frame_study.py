"""Offline benchmark only. Run on a disposable, unlocked API 34+ emulator."""

import json
import os
import subprocess
import sys
import time
import uuid
from pathlib import Path

SERIAL = os.environ.get("ANDROID_SERIAL", "")
if not SERIAL.startswith("emulator-"):
    raise SystemExit(
        "Use a disposable emulator (wm overrides change display settings)."
    )
TARGET = "com.kevinzonda.paseo.benchmark"
ACTIVITY = TARGET + "/com.kevinzonda.paseo.BenchmarkActivity"
CSV = f"/sdcard/Android/data/{TARGET}/files/frames.csv"
PRESETS = {
    "phone": (1080, 2400, 420),
    "phoneQ": (1440, 3200, 560),
    "tab": (1440, 2560, 280),
    "tab4": (2160, 3840, 420),
}
if len(sys.argv) < 2:
    raise SystemExit("Usage: frame_study.py OUTPUT_DIR SCREEN [...]")
ROOT = Path(sys.argv[1])
ROOT.mkdir(exist_ok=True, parents=True)


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], timeout=90)


def shell(cmd):
    return adb("shell", cmd).decode(errors="replace").strip()


def setup(name):
    if name[:-1] not in PRESETS or name[-1:] not in {"P", "L"}:
        raise ValueError(f"Unknown screen {name!r}")
    w, h, dpi = PRESETS[name[:-1]]
    rotation = int(name.endswith("L"))
    shell(
        f"am force-stop {TARGET}; wm size {w}x{h}; wm density {dpi}; sleep 1; wm user-rotation lock {rotation}"
    )
    time.sleep(1.2)
    if rotation:
        w, h = h, w
        if "lock 1" not in shell("wm user-rotation"):
            shell("wm fixed-to-user-rotation enabled; wm user-rotation lock 1; sleep 2")
    return w, h, dpi


def wait_for_input():
    # Compose can be ready while the launch animation still owns input.
    deadline = time.monotonic() + 10
    previous = None
    while time.monotonic() < deadline:
        # SurfaceFlinger can retain hidden splash layers after the transition.
        state = shell("dumpsys window | grep mCurrentFocus || true")
        if ACTIVITY in state and state == previous:
            return
        previous = state
        time.sleep(0.35)
    raise RuntimeError(f"Benchmark window not ready for input: {state[:300]}")


def run(name, dims, sample, glass=1, repeats=2, suffix="", rapid=False):
    if sample not in {"text", "mixed", "code"} or glass not in range(3):
        raise ValueError(f"Invalid sample or glass level: {sample!r}, {glass}")
    if repeats < 0 or (not repeats and sample != "text"):
        raise ValueError("REPEATS=0 requires SAMPLES=text")
    w, h, dpi = dims
    base = ROOT / f"{name}-{sample}-{glass}{suffix}"
    print(time.strftime("%H:%M:%S"), base.name, flush=True)
    marker = f"grep '^R,' {CSV} 2>/dev/null | tail -1"
    previous = shell(marker)
    status = shell(
        f"am start -S -W -n {ACTIVITY} --ez recordFrames true --es sample {sample} --ei glass {glass}"
    )
    if "Status: ok" not in status:
        raise RuntimeError(status)
    for attempt in range(25):
        ready = shell(marker)
        if ready.startswith("R,") and ready != previous:
            break
        time.sleep(0.4)
    else:
        raise RuntimeError(status + " no ready marker: " + shell(f"tail -3 {CSV}"))
    if list(map(int, ready.split(",")[2:5])) != [w, h, dpi]:
        raise RuntimeError("Unexpected window " + ready)
    time.sleep(0.65)
    wait_for_input()
    dp = dpi / 160
    wide = min(w, h) / dp >= 480 and w / dp >= 760
    x = int(w * (0.73 if wide else 0.55))
    a, b = (
        round(h * (0.33 if h / dp < 480 else 0.26)),
        round(h * (0.58 if h / dp < 480 else 0.66)),
    )
    commands, labels = [], []
    # Only keep events from this process. Old events can remain across retries.
    pid = shell(f"pidof {TARGET}")
    if not pid.isdigit():
        raise RuntimeError("Could not identify the benchmark process")

    def swipe(label, sx, sy, ex, ey, duration, settle):
        commands.append(f"input swipe {sx} {sy} {ex} {ey} {duration}; sleep {settle}")
        labels.append(label)

    for _ in range(repeats):
        for sign in ("down", "up"):
            start, end = (a, b) if sign == "down" else (b, a)
            if rapid:
                for speed in (340, 155, 155):
                    swipe(sign, x, start, x, end, speed, 0.25)
            else:
                for speed in (370, 310, 155):
                    swipe(sign, x, start, x, end, speed, 0.21 if speed > 200 else 0.55)
        if rapid:
            for _ in range(2):
                swipe("down", x, a, x, b, 115, 0.04)
                swipe("up", x, b, x, a, 115, 0.04)
    if sample == "text" and (not wide or repeats == 0):
        if wide:
            # The first ~80 dp on a tablet can be a non-swipeable navigation rail.
            # Start with the session pane closed, regardless of the saved preference.
            close = 230 if w < h else 300
            swipe("setup", round(close * dp), h // 2, round(44 * dp), h // 2, 360, 1)
        if rapid:
            commands.append("sleep 1.4")
        for cycle in range(5):
            # Exercise both immediate reuse and the old 10 s expiry boundary.
            if rapid and cycle in (2, 4):
                commands.append("sleep 12")
            for side in ("right", "left"):
                sx, ex = (242, 43) if side == "left" else (67, 351)
                if wide:
                    sx, ex = (close, 44) if side == "left" else (153, 501)
                swipe(
                    side,
                    round(sx * dp),
                    h // 2,
                    round(ex * dp),
                    h // 2,
                    350,
                    0.85 if wide else 0.52,
                )
    failure = ""
    try:
        shell("; ".join(commands))
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as exc:
        failure = type(exc).__name__
    time.sleep(0.55)
    data = shell("cat " + CSV).replace("\r", "")
    touches = [s.split(",") for s in data.splitlines() if s.startswith("T,")]
    actions = [t[2] for t in touches]
    count = actions.count("0")
    print(
        ready,
        data.count("F,"),
        "frames,",
        count,
        "/",
        len(labels),
        "gestures",
        flush=True,
    )
    anrs = [
        line
        for line in shell("logcat -b events -d -s am_anr:I").splitlines()
        if f",{pid},{TARGET}," in line
    ]
    if anrs:
        failure = "ANR"
    elif not failure and (actions != ["0", "1"] * len(labels) or data.count("R,") != 1):
        failure = "Missing or cancelled gestures, or activity restarted"
    if failure:
        # Never overwrite a failed attempt with the retry, including another failure.
        rejected = base.with_suffix(
            f".{time.time_ns()}-{uuid.uuid4().hex[:8]}.rejected"
        )
        rejected.write_text(data + "\n", encoding="utf8")
        rejected.with_suffix(".failure").write_text(
            json.dumps({"reason": failure, "events": anrs, "labels": labels}),
            encoding="utf8",
        )
        raise RuntimeError(f"{failure}: {rejected}")
    base.with_suffix(".csv").write_text(data + "\n", encoding="utf8")
    base.with_suffix(".json").write_text(json.dumps(labels), encoding="utf8")


if __name__ == "__main__":
    if not sys.argv[2:]:
        raise SystemExit("Provide at least one screen, e.g. phoneP or tab4L")
    for name in sys.argv[2:]:
        dims = setup(name)
        for sample in os.getenv("SAMPLES", "text,mixed,code").split(","):
            for n in range(2):
                try:
                    run(
                        name,
                        dims,
                        sample,
                        int(os.getenv("GLASS", "1")),
                        int(os.getenv("REPEATS", "2")),
                        rapid=os.getenv("RAPID") == "1",
                    )
                    break
                except RuntimeError as error:
                    print(error, flush=True)
                    if n:
                        raise
                    dims = setup(name)
