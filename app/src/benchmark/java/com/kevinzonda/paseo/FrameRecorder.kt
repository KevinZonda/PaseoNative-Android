package com.kevinzonda.paseo

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.FrameMetrics.*
import android.view.MotionEvent
import android.view.Window
import java.io.File

// Opt-in only. Keep disk writes and formatting off the UI and Render threads.
internal class FrameRecorder(private val window: Window) : AutoCloseable {
    private val thread = HandlerThread("frame-study").apply { start() }
    private val handler = Handler(thread.looper)
    private val file = File(window.context.getExternalFilesDir(null), "frames.csv").bufferedWriter()
    private val fields = intArrayOf(INTENDED_VSYNC_TIMESTAMP, VSYNC_TIMESTAMP, TOTAL_DURATION, DEADLINE,
        INPUT_HANDLING_DURATION, ANIMATION_DURATION, LAYOUT_MEASURE_DURATION, DRAW_DURATION,
        SYNC_DURATION, COMMAND_ISSUE_DURATION, SWAP_BUFFERS_DURATION, GPU_DURATION, FIRST_DRAW_FRAME)
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
        file.appendLine("F,$lost," + fields.joinToString(",") { metrics.getMetric(it).toString() })
        scheduleFlush()
    }
    private val flush = Runnable { file.flush() }
    private fun scheduleFlush() {
        if (!handler.hasCallbacks(flush)) handler.postDelayed(flush, 200)
    }
    init { window.addOnFrameMetricsAvailableListener(listener, handler) }

    fun ready() {
        val view = window.decorView
        val description = "R,${System.nanoTime()},${view.width},${view.height},${view.resources.displayMetrics.densityDpi},${view.display.refreshRate}"
        handler.post { file.appendLine(description); file.flush() }
    }

    fun touch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) return
        val mark = "T,${event.eventTime * 1_000_000L},${event.actionMasked},${event.x.toInt()},${event.y.toInt()}"
        handler.post { file.appendLine(mark); scheduleFlush() }
    }

    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        handler.post { handler.removeCallbacks(flush); file.close(); thread.quitSafely() }
    }
}
