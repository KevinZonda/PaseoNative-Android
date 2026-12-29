package com.kevinzonda.paseo.ui

import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kevinzonda.paseo.navigation.LocalPageActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// Wait for a distinct frame AND for queued input/traversal to drain. Don't run
// multiple slices in one idle callback, even on a very fast device.
private suspend fun idleFrame() {
    withFrameNanos { }
    suspendCancellableCoroutine { continuation ->
        val queue = Looper.myQueue()
        val idle = MessageQueue.IdleHandler {
            continuation.resume(Unit)
            false
        }
        queue.addIdleHandler(idle)
        continuation.invokeOnCancellation { queue.removeIdleHandler(idle) }
    }
}

internal val LocalDrawerWarmup = compositionLocalOf<DrawerWarmup?> { null }

internal class DrawerWarmup : NestedScrollConnection {
    private var touching = false
    private var lastInput = SystemClock.uptimeMillis()
    private var step by mutableIntStateOf(0)
    val mounted by derivedStateOf { step > 0 }
    val measure by derivedStateOf { step >= 2 }
    val dock by derivedStateOf { step >= 3 }
    val list by derivedStateOf { step >= 4 }
    var ready by mutableStateOf(false)
        private set

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        lastInput = SystemClock.uptimeMillis()
        return Offset.Zero
    }

    val observeInput = Modifier.nestedScroll(this).pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(false, PointerEventPass.Initial)
            touching = true
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                touching = false
                lastInput = SystemClock.uptimeMillis()
            }
        }
    }

    private suspend fun nextSlice() {
        do {
            val wait = 150 - (SystemClock.uptimeMillis() - lastInput)
            if (touching || wait > 0) delay(maxOf(32L, wait))
            idleFrame()
        } while (touching || SystemClock.uptimeMillis() - lastInput < 150)
    }

    // Keep list keys and its saved anchor intact. Only change how much of its
    // viewport is measured on each hidden pass, never place or draw those rows.
    val viewport = Modifier.layout { child, bounds ->
        val height = minOf(bounds.maxHeight, ((step - 3) * 56).dp.roundToPx())
        val rows = child.measure(bounds.copy(minHeight = height, maxHeight = height))
        layout(bounds.maxWidth, bounds.maxHeight) { rows.place(0, 0) }
    }

    suspend fun prepare(heightDp: Int, directory: suspend () -> Unit) {
        nextSlice()
        directory()
        // Mount the shell, measure header, add dock, then grow one row at a time.
        repeat(3 + (heightDp + 55) / 56) {
            nextSlice()
            step++
        }
        nextSlice()
        ready = true
    }
}

// One attempt per chat host. A real drag always wins, even mid-slice.
// After the first visit the usual ten-second close policy is solely in charge.
@Composable
internal fun rememberDrawerWarmup(
    drawer: SidePanelState,
    host: String?,
    heightDp: Int,
    prepare: (suspend () -> Unit)?,
    visible: Boolean = drawer.isOpen,
): DrawerWarmup? {
    if (prepare == null) return null
    var visited by remember(drawer, host) { mutableStateOf(false) }
    if (visible) {
        SideEffect { visited = true }
        return null
    }
    if (visited || !LocalPageActive.current ||
        !LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    ) return null
    val warmup = remember(drawer, host) { DrawerWarmup() }
    val latest by rememberUpdatedState(prepare)
    LaunchedEffect(warmup) { warmup.prepare(heightDp) { latest() } }
    return warmup
}
