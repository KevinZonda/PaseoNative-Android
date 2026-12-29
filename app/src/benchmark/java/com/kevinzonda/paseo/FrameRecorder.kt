package com.kevinzonda.paseo

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.FrameMetrics.*
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.foundation.lazy.LazyListState
import androidx.core.os.trace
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
    var transcript: LazyListState? = null
    private var pressedList: LazyListState? = null
    private var startIndex = 0
    private var startOffset = 0
    private var moved = false
    private var markPosition = ""
    private var until = 0L
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val list = pressedList
        // Repeat until release/settling so dropped frames never count as displayed.
        if (moved && list != null && list === transcript && System.nanoTime() < until &&
            (list.firstVisibleItemIndex != startIndex || list.firstVisibleItemScrollOffset != startOffset)
        ) {
            trace(markPosition) {}
        }
        true
    }

    init {
        window.addOnFrameMetricsAvailableListener(listener, handler)
        window.decorView.viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    fun ready() {
        val view = window.decorView
        val description = "R,${System.nanoTime()},${view.width},${view.height},${view.resources.displayMetrics.densityDpi},${view.display.refreshRate}"
        handler.post { file.appendLine(description); file.flush() }
    }

    fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moved = false
                pressedList = transcript
                transcript?.let {
                    startIndex = it.firstVisibleItemIndex
                    startOffset = it.firstVisibleItemScrollOffset
                }
                markPosition = "PaseoScroll " + event.eventTime
                until = Long.MAX_VALUE
            }
            MotionEvent.ACTION_MOVE -> {
                moved = true
                return
            }
            MotionEvent.ACTION_UP -> until = (event.eventTime + 450L) * 1_000_000L
            MotionEvent.ACTION_CANCEL -> pressedList = null
        }
        val mark = "T,${event.eventTime * 1_000_000L},${event.actionMasked},${event.x.toInt()},${event.y.toInt()}"
        handler.post { file.appendLine(mark); scheduleFlush() }
    }

    override fun close() {
        window.decorView.viewTreeObserver.removeOnPreDrawListener(preDraw)
        window.removeOnFrameMetricsAvailableListener(listener)
        handler.post { handler.removeCallbacks(flush); file.close(); thread.quitSafely() }
    }
}
