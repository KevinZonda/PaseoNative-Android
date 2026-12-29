package com.kevinzonda.paseo.macrobenchmark

import android.content.Intent
import android.graphics.Rect
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET = "com.kevinzonda.paseo.benchmark"
private const val ACTIVITY = "com.kevinzonda.paseo.BenchmarkActivity"

@RunWith(AndroidJUnit4::class)
class ChatScrollBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun glassOff() = scroll(0)
    @Test fun glassSoft() = scroll(1)
    @Test fun glassGlow() = scroll(2)

    private fun scroll(glass: Int) {
        val iterations = InstrumentationRegistry.getArguments().getString("scrollIterations", "5").toInt()
        lateinit var bounds: Rect
        benchmark.measureRepeated(
            packageName = TARGET,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Full(),
            iterations = iterations,
            setupBlock = {
                startActivityAndWait(
                    Intent().setClassName(TARGET, ACTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra("glass", glass)
                )
                check(device.wait(Until.hasObject(By.res("benchmark_ready")), 20_000) == true) {
                    "The offline transcript did not become ready"
                }
                check(device.displayWidth > device.displayHeight) { "Run on a landscape tablet" }
                val chat = checkNotNull(device.findObject(By.res("benchmark_chat"))) {
                    "The transcript is missing its benchmark_chat tag"
                }
                bounds = chat.visibleBounds
                check(!bounds.isEmpty && chat.isScrollable) { "Expected a scrollable transcript" }
            },
        ) {
            // Stay inside the chat pane and away from the floating header and composer.
            // The reverse-layout list starts at the most recent message.
            val x = bounds.centerX()
            val top = bounds.top + bounds.height() / 4
            val bottom = bounds.bottom - bounds.height() / 3
            repeat(3) { check(device.swipe(x, top, x, bottom, 64)) }
            repeat(3) { check(device.swipe(x, bottom, x, top, 64)) }
            device.waitForIdle()
        }
    }
}
