package com.kevinzonda.paseo.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

// Distances are measured from the logical start edge. Reserve both halves of
// the 20dp resize handle even when the divider is moving.
internal fun sessionSwipeRegion(
    shown: Boolean,
    start: Float,
    visible: Float,
    halfHandle: Float,
    moving: Boolean = false,
): Boolean {
    if (visible > 0f && abs(start - visible) <= halfHandle) return false
    // During a spring the committed preference still describes the previous
    // endpoint. A new drag can interrupt it from either visible surface.
    return moving || shown == (start < visible)
}

internal class TabletSessionDrag(private val closing: Boolean, private val origin: Float) {
    var fraction = origin
        private set

    fun advance(delta: Float) {
        // Discard overshoot at each edge. Reversing direction should move the
        // panel immediately even if the finger has travelled beyond its width.
        fraction = (fraction + delta).coerceIn(0f, 1f)
    }

    fun shouldOpen(velocityDp: Float) =
        panelDestination(PanelSide.Sessions, closing, fraction, fraction - origin, velocityDp) ==
            PanelSide.Sessions
}

@Composable
internal fun Modifier.tabletSessionGestures(
    enabled: Boolean,
    shown: Boolean,
    widthPx: Float,
    state: TabletSessionMotion,
    excluded: (PointerId) -> Boolean,
): Modifier {
    if (!enabled || widthPx <= 0f) return this
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val rtl = direction == LayoutDirection.Rtl
    val edge = WindowInsets.systemGestures
    val left = edge.getLeft(density, direction)
    val right = edge.getRight(density, direction)
    val top = edge.getTop(density)
    val bottom = edge.getBottom(density)
    val currentShown by rememberUpdatedState(shown)
    val isExcluded by rememberUpdatedState(excluded)
    return pointerInput(state, widthPx, rtl, left, right, top, bottom) {
        val sign = if (rtl) -1f else 1f
        val slop = maxOf(15.dp.toPx(), viewConfiguration.touchSlop)
        val halfHandle = 10.dp.toPx()
        val tracker = VelocityTracker()
        awaitEachGesture {
            // Children get first refusal in the Main pass. A clickable row may
            // consume down, but scrolling, text selection and multi-touch win.
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = down.position
            if (down.type != PointerType.Touch || currentEvent.changes.size != 1 || isExcluded(down.id) ||
                start.x < left || start.x >= size.width - right ||
                start.y < top || start.y >= size.height - bottom
            ) return@awaitEachGesture
            val fromStart = if (rtl) size.width - start.x else start.x
            val visible = state.fraction * widthPx
            if (!sessionSwipeRegion(currentShown, fromStart, visible, halfHandle, state.moving))
                return@awaitEachGesture
            val closing = fromStart < visible

            tracker.resetTracking()
            tracker.addPosition(down.uptimeMillis, start)
            // Do not interrupt an existing animation until the drag wins.
            var change: PointerInputChange
            while (true) {
                change = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
                if (change.id != down.id || change.isConsumed || !change.pressed ||
                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                ) return@awaitEachGesture
                val delta = change.position - start
                if (abs(delta.y) >= viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x))
                    return@awaitEachGesture
                tracker.addPosition(change.uptimeMillis, change.position)
                if (abs(delta.x) < slop) continue
                if (abs(delta.x) < abs(delta.y) * 1.25f || (delta.x * sign < 0f) != closing)
                    return@awaitEachGesture
                break
            }
            val drag = TabletSessionDrag(closing, state.fraction)
            val token = state.begin()
            var released = false
            try {
                var previousX = start.x
                while (true) {
                    change.consume()
                    drag.advance((change.position.x - previousX) * sign / widthPx)
                    state.drag(token, drag.fraction)
                    previousX = change.position.x
                    val next = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (next.id != down.id || next.isConsumed) break
                    if (!next.pressed) {
                        // A pause before lifting must not replay an earlier fling.
                        val speed = if (next.uptimeMillis - change.uptimeMillis > 60) 0f
                            else tracker.calculateVelocity().x * sign
                        state.finish(token, drag.shouldOpen(speed / density.density), speed / widthPx)
                        released = true
                        break
                    }
                    tracker.addPosition(next.uptimeMillis, next.position)
                    change = next
                }
            } finally {
                if (!released) state.cancel(token)
            }
        }
    }
}
