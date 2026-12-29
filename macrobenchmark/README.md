# 横屏聊天滚动基准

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
