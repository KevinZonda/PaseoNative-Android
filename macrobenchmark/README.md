# 横屏聊天滚动基准

## 多尺寸滑动与逐帧排查

下方脚本用于一次性 API 34+ 模拟器，会修改模拟器的窗口分辨率、密度和旋转锁定。请用 `-read-only -no-snapshot` 启动，测试后关闭该实例。它与下文的真机 Macrobenchmark 相互独立。需要 Python、pandas、numpy、perfetto 和 PATH 中的 adb。

在仓库根目录运行，将序列号改为测试实例。帧采集只在 benchmark 变体显式传入 `recordFrames` 时开启。

对比优化前后时，使用同一个基准采集器、手势顺序、侧栏初始状态和模拟器图形后端。在应用运行时用 `adb shell dumpsys gfxinfo com.kevinzonda.paseo.benchmark` 检查 Pipeline。若模拟器的 OpenGL 转译通道阻塞，可在支持 Vulkan 的一次性模拟器中，在启动应用前用 `adb shell setprop debug.hwui.renderer skiavk` 做独立的成对复测。两版都要复测，不能将后端切换产生的差异算作应用收益。

```powershell
$env:ANDROID_SERIAL = "emulator-5568"
.\gradlew.bat :app:assembleBenchmark
adb install -r -t app/build/outputs/apk/benchmark/app-benchmark.apk
adb shell cmd package compile -f -m speed com.kevinzonda.paseo.benchmark
$results = "app/build/frame-study/run1"
New-Item -ItemType Directory -Force $results | Out-Null
adb push macrobenchmark/frames.pbtxt /data/local/tmp/frames.pbtxt
$pidTrace = adb shell "cat /data/local/tmp/frames.pbtxt | perfetto --txt --background -c - -o /data/misc/perfetto-traces/frames.pftrace"
python macrobenchmark/frame_study.py "$results/main" tabP tabL tab4P tab4L
$env:SAMPLES = "text"
$env:REPEATS = "0"
python macrobenchmark/frame_study.py "$results/sidebar" tabP tabL tab4P tab4L
Remove-Item Env:SAMPLES, Env:REPEATS
Start-Sleep -Seconds 3
adb pull /data/misc/perfetto-traces/frames.pftrace "$results/frames.pftrace"
python macrobenchmark/analyze_frames.py $results "$results/frames.pftrace"
```

Perfetto 配置每 2 秒落盘，最多录制 430 秒。以上示例为平板。手机单独开一轮，改用新的结果目录和跟踪文件名，将屏幕参数换为 `phoneP phoneL phoneQP phoneQL`。手机长文本场景已包含侧栏手势，可省略 sidebar 一轮。可在同一启动周期向分析脚本传入多个跟踪文件。不同启动周期的单调时钟会重叠，请分目录分析或用结果目录下的 `trace-map.json` 将采集子目录映射到对应跟踪文件名数组。省略跟踪文件时只汇总应用帧。

- `P` 为竖屏，`L` 为横屏。手机为 1080×2400 和 1440×3200，平板为 1440×2560 和 2160×3840。检查实际窗口尺寸后开始注入手势。
- 复测快速折返和侧栏重开时，设置 `$env:RAPID = "1"` 和 `$env:SAMPLES = "text"`，单独运行 `phoneP`。每轮纵向手势先下后上各滑三次，再以 115 ms 交替滑动四次。五次打开左栏的第 3、5 次会多等 12 秒。按 `gestures.csv` 的时间顺序区分首次、连续和等待重开，分别比较按下后 175 ms 内的 `frames.csv` 绘制峰值与 `present.csv` 显示间隔。请使用单独的输出目录，结束后移除这两个环境变量。
- `SAMPLES` 默认为 `text,mixed,code`，分别测试长段落、多组件混排和折叠代码块。`GLASS` 默认 1，可指定 0 或 2。每次使用独立输出子目录。
- `gestures.csv` 记录每次滑动、触摸阶段帧数和最大帧耗时。准备动作和已知无效的导航栏落点不计入分位数。少于 4 帧的手势标记为 `insufficient frames`，仍保留已有帧，零帧手势需单独排查。记录了触摸不代表目标一定发生位移，还需核对实际画面。
- 采集器检查当前应用进程的 `am_anr` 事件和触摸序列。检测到 ANR、注入失败或手势缺失时，保留带时间戳的 `.rejected` 原始数据和 `.failure` 原因，重试一次。异常轮次须单独报告。系统级 ANR 和延迟写入的日志仍需人工核对。
- `frames.csv` 以按下至松手后最多 450 ms 为窗口，排除首帧，下一手势会截断窗口。时间戳单位纳秒，阶段耗时单位毫秒。`late.csv` 按 TOTAL_DURATION 减 DEADLINE 的正超期值降序排列。
- `present.csv` 按 Perfetto FrameTimeline 的 display token 关联实际显示时间，仅计算同一触摸期间生成的相邻显示帧间隔。不要将应用总耗时直接当作屏幕帧间隔。小样本 P99 易受单个极端值影响。
- 有 Perfetto 轨迹时，`first-present.csv` 为每次手势保留一行。`waitMs` 从 DOWN 事件时间算到在这次触摸期间开始、最早实际显示的应用帧，包含延迟到 UP 之后才显示的帧。它不能证明这帧已经展示了输入造成的变化。`afterUp` 标记首个匹配帧在松手时或之后才显示，`duringTouch` 为松手前已显示的匹配帧数。`inFlightAtDown` 和 `lastInFlightMs` 单独统计按下前已开始、按下时尚未显示的帧数和最后一帧距按下的显示时间。已丢弃帧不计入。
- `first-present-runs.csv` 按轮次、屏幕、内容、滑动轴和玻璃设置汇总首帧等待的 P50、P95、P99 和最大值，单位 ms。未匹配的手势保留空值，先核对 `gestures` 和 `matched`。只匹配一帧时仍有首帧等待，但没有相邻帧间隔。执行 `python -m unittest discover -s macrobenchmark -p test_first_present.py` 可回归这些情况。
- `move-present.csv` 从同一进程的 DOWN/UP 时间定位首次 MOVE。应用处理完 MOVE 后，按 `draw-VRI[BenchmarkActivity]` 及其所属的 `Choreographer#doFrame` 令牌匹配实际显示的第一帧。只考虑下次手势开始前、且在抬手后最多 450 ms 内开始绘制的帧。丢弃帧不参与匹配。该指标不保证内容已越过滑动阈值或发生可见位移。
- `moveDispatchMs` 为 MOVE 事件时间至应用开始处理的间隔，`postAndWaitMs` 为其中与主线程等待渲染重叠的部分。之后依次是应用处理时长 `moveHandlingMs` 和处理结束至绘制开始的等待 `drawWaitMs`。`moveToShowMs` 从应用开始处理 MOVE 算至实际显示，`downToShowMs` 从按下算至同一帧显示。`move-present-runs.csv` 分别汇总两者的 P50、P95、P99。所有耗时单位为 ms。
- 纵向滑动额外记录 `downToScrollMs`。从按下开始，等首个 MOVE 处理完成后，找到实际显示且主列表首项索引或像素偏移相对按下时已改变的第一帧。benchmark 在 pre-draw 写入 `PaseoScroll`，按进程、按下时间和同一帧令牌匹配。`scrollToken` 可与 MOVE 对应的 `token` 对照，`scrollAfterUp` 标出抬手后才呈现的结果。列表触边未移动、横向手势、旧版 APK 或缺少标记时留空，汇总时查看 `scrollMatched`。该指标描述列表位置变化，不能排除惯性滚动或数据更新。
- 起滑各阶段按时间顺序为 `downToMoveMs`（按下到首个 MOVE 的事件时间）、`moveDispatchMs`、`moveHandlingMs`、`scrollDrawWaitMs`（处理结束至首个位移帧开始绘制）、`scrollDrawToRenderMs`（绘制开始至 RenderThread 开始 DrawFrames）、`scrollRenderMs`（DrawFrames 耗时）和 `scrollRenderToShowMs`（DrawFrames 结束至显示）。同一次手势各段之和为 `downToScrollMs`。后面三段仅在位移帧令牌唯一且完整落在绘制到显示区间时记录，汇总覆盖数见 `scrollRenderMatched`。另列的 `scrollPostAndWaitMs` 为按下至位移帧显示期间主线程 postAndWait 的时间并集，与各阶段重叠，不能相加。
- `moveSemanticsMs` 统计首次 MOVE 事件发生至应用开始处理期间，主线程与 Compose 的 `checkForSemanticsChanges` 重叠的墙钟时间。它包含调度等待，已计入 `moveDispatchMs`。同一进程没有这类切片时留空，有切片但无重叠时为 0。汇总中的 `semanticsMatched` 为有观测值的手势数。
- 记录 MOVE 需使用包含 input、view、gfx 的新版 `frames.pbtxt`，文件上限 550 MB。老轨迹、跟踪缺失、多个轨迹重复命中同一手势时，检查 `reason` 及 `matched`，缺失值不计入分位数。多个轨迹须使用不同文件名。执行 `python -m unittest discover -s macrobenchmark -p "test_*present.py"` 可回归两类指标。
- `move-render.csv` 只检查上述 MOVE 对应帧。按进程和令牌定位唯一的 RenderThread `DrawFrames`，记录绘制耗时、与主线程 `postAndWait` 的重叠时长、取出和交还缓冲区的 `dequeueBuffer`、`queueBuffer` 及 Vulkan `QueueSubmit`。各项按同类切片的时间并集计时，单位 ms。同一帧的各项有重叠，不可相加。它们包含调度等待，不能直接换算成 GPU 执行时间。`move-render-runs.csv` 按阶段给出覆盖率和分位数。无对应切片、无等待重叠或令牌不唯一时，相应指标留空。
- 启动时脚本检查窗口连续两次持有焦点。比较首次运行和后续运行时，在独立启动的两个模拟器上分别以 0、1、1、0 和 1、0、0、1 的顺序执行同一组手势，每轮使用独立子目录。避免把首次运行开销归入某一档玻璃。
- 对比版本时使用独立子目录，匹配编译模式、初始侧栏状态、手势参数、模拟器启动时长与后台负载，交替运行多轮。先检查 `coverage.csv` 的未匹配手势、丢帧和有效间隔数，再按 `run-layouts.csv`、`present-runs.csv` 和 `present-direction.csv` 比较同场景 P95/P99。`layouts.csv` 和 `present-summary.csv` 会合并不同轮次，不适合直接做版本对比。

## 真机横屏玻璃基准

用同一台 Android 14 及以上的实体平板，比较「关」「柔和」「凝光」三档玻璃。测试目标 `com.kevinzonda.paseo.benchmark` 继承 Release 的 R8 优化和资源压缩，使用本地调试签名，关闭调试，允许性能分析。测试驱动在独立进程中运行。样本来自本地生成的 240 条聊天记录，无需连接主机。

## 运行

解锁平板，切到横屏全屏，保持分辨率、刷新率和电源模式一致。用 `adb devices` 确认测试设备，在项目根目录运行以下命令。

```powershell
.\gradlew.bat :macrobenchmark:connectedBenchmarkAndroidTest
```

每档默认运行 5 轮。每轮重新打开同一会话，等列表就绪，在聊天栏内向下滑动 3 次，再向上滑动 3 次。使用 `CompilationMode.Full()` 降低运行时编译的影响。启动和准备数据在计时范围之外。比较两个版本时，保持相同测试参数，并等设备冷却后再测。

仅在模拟器上检查测试流程时，可临时允许模拟器并缩短到每档 1 轮。模拟器数据不能用来判断真机性能。

```powershell
.\gradlew.bat :macrobenchmark:connectedBenchmarkAndroidTest `
  "-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR" `
  "-Pandroid.testInstrumentationRunnerArguments.scrollIterations=1"
```

## 看结果

Gradle 输出中可以看到 `glassOff`、`glassSoft`、`glassGlow` 三组结果。以下 PowerShell 片段读取最近一次运行的汇总。

```powershell
$report = Get-ChildItem macrobenchmark/build/outputs -Recurse -Filter '*-benchmarkData.json' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$report.FullName
$data = Get-Content -LiteralPath $report.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
$data.benchmarks | ForEach-Object {
    $metrics = $_.sampledMetrics
    [pscustomobject]@{
        Test = $_.name
        OverrunP95 = $metrics.frameOverrunMs.P95
        OverrunP99 = $metrics.frameOverrunMs.P99
        CpuP95 = $metrics.frameDurationCpuMs.P95
        CpuP99 = $metrics.frameDurationCpuMs.P99
    }
} | Format-Table
```

先看 `frameOverrunMs` 的 P95 和 P99，单位为毫秒，正值表示超过该帧的显示期限，越低越好。`frameDurationCpuMs` 反映 UI 线程和 RenderThread 的 CPU 耗时。结合帧数、同目录下的 Perfetto 跟踪和 [FrameTimingMetric 说明](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics) 判断瓶颈。三档之间的差异包含所有随外观切换的绘制工作，无法单独量出某个着色器的开销。
