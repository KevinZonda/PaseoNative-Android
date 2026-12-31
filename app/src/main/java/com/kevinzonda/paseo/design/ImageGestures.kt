package com.kevinzonda.paseo.design

import androidx.compose.animation.core.*
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.feature.media.RichZoom
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Same centered, fitted rectangle as the painter, including its letterbox margins. */
internal class ImageViewport(val size: IntSize, val ratio: Float) {
    val ready = size.width > 0 && size.height > 0 && ratio > 0f && ratio.isFinite()
    val width = if (ready) min(size.width.toFloat(), size.height * ratio) else 0f
    val height = if (ready) min(size.height.toFloat(), size.width / ratio) else 0f
    val center = Offset(size.width / 2f, size.height / 2f)
    private val fill = if (ready) max(size.width / width, size.height / height) else 1f
    // Fit a long screenshot to the screen width. Cap extreme or malformed aspect ratios.
    val maxZoom = fill.coerceIn(8f, 64f)
    val doubleTapZoom = fill.coerceIn(2.5f, maxZoom)

    fun contains(point: Offset, zoom: RichZoom): Boolean {
        val relative = point - center - zoom.offset
        return abs(relative.x) <= width * zoom.scale / 2f &&
            abs(relative.y) <= height * zoom.scale / 2f
    }

    fun atEdge(zoom: RichZoom, dx: Float): Boolean {
        val bound = ((width * zoom.scale - size.width) / 2f).coerceAtLeast(0f)
        return (if (dx > 0) zoom.offset.x else -zoom.offset.x) >= bound - .5f
    }

    fun dismissPull(distance: Float, velocity: Float, flingDistance: Float): Boolean =
        ready && (distance > size.height * .2f ||
            (distance > flingDistance && velocity > flingDistance * 18f))
}

// A pan already consumed part of this swipe. Forward only the distance past
// the image edge, as absolute positions so slow frames never lose movement.
private class EdgeDrag(
    scope: CoroutineScope,
    pager: PagerState,
    private val width: Float,
    motion: Boolean,
) {
    private val origin = pager.currentPage
    private val positions = Channel<Float>(Channel.CONFLATED)
    private var distance = 0f
    private var target = origin

    init {
        scope.launch {
            pager.scroll(MutatePriority.UserInput) {
                var applied = 0f
                for (position in positions) applied += scrollBy(position - applied)
            }
            if (motion) pager.animateScrollToPage(target, animationSpec = tween(PaseoMotion.Move))
            else pager.scrollToPage(target)
        }
    }

    fun update(pixels: Float) {
        distance = pixels.coerceIn(-width, width)
        positions.trySend(distance)
    }

    fun finish(cancel: Boolean) {
        if (!cancel && abs(distance) >= width * .2f) target += if (distance > 0f) 1 else -1
        positions.close()
    }
}

internal class ImageGestureState(
    val image: ImageViewport,
    private val scope: CoroutineScope,
    private val motion: Boolean,
) {
    var zoom by mutableStateOf(RichZoom())
        private set
    var pull by mutableFloatStateOf(0f)
    private var animation: Job? = null
    private var pendingTap: Job? = null
    private var previousTap = Offset.Zero
    private var previousTime = 0L
    private var edge: EdgeDrag? = null
    private var overrun = 0f

    fun cancelEdge() {
        edge?.finish(cancel = true)
        edge = null
        overrun = 0f
    }

    fun stop() {
        cancelEdge()
        animation?.cancel()
        pendingTap?.cancel()
    }

    fun begin() {
        cancelEdge()
        animation?.cancel()
        pull = 0f
    }

    fun move(focus: Offset, factor: Float, pan: Offset) {
        zoom = zoom.move(image.size, image.ratio, focus, factor, pan)
    }

    fun pan(delta: Offset, pager: PagerState?, layout: LayoutDirection, slop: Float) {
        val before = zoom.offset.x
        val dx = delta.x + overrun
        move(image.center, 1f, Offset(dx, delta.y))
        if (pager == null || pager.pageCount < 2) return
        overrun = dx - (zoom.offset.x - before)
        val distance = (abs(overrun) - slop).coerceAtLeast(0f)
        val forward = (overrun < 0f) == (layout == LayoutDirection.Ltr)
        if (edge == null) {
            val canPage = if (forward) pager.canScrollForward else pager.canScrollBackward
            if (!canPage) overrun = 0f
            if (!canPage || distance == 0f) return
            edge = EdgeDrag(scope, pager, image.size.width.toFloat(), motion)
        }
        edge?.update(if (forward) distance else -distance)
    }

    fun step(increase: Boolean) {
        zoomTo(if (increase) zoom.scale * 2f else zoom.scale / 2f)
    }

    fun zoomTo(level: Float, focus: Offset = image.center) {
        stop()
        val from = zoom
        val target = level.coerceIn(1f, image.maxZoom)
        val end = if (target == 1f) RichZoom()
            else from.move(image.size, image.ratio, focus, target / from.scale, Offset.Zero)
        if (!motion || from == end) {
            zoom = end
            return
        }
        animation = scope.launch {
            animate(0f, 1f, animationSpec = tween(PaseoMotion.Move)) { fraction, _ ->
                val factor = 1f + (target / from.scale - 1f) * fraction
                zoom = from.move(image.size, image.ratio, focus, factor, Offset.Zero)
            }
            zoom = end
        }
    }

    fun settlePan(velocity: Offset) {
        edge?.let {
            it.finish(cancel = false)
            edge = null
            overrun = 0f
            return
        }
        if (zoom.scale <= 1.04f) {
            zoomTo(1f)
        } else if (motion && velocity.isFinite && velocity.getDistance() > 100f) {
            val from = zoom
            animation = scope.launch {
                Animatable(Offset.Zero, Offset.VectorConverter)
                    .animateDecay(velocity, exponentialDecay(frictionMultiplier = 1.6f)) {
                        zoom = from.move(image.size, image.ratio, image.center, 1f, value)
                    }
            }
        }
    }

    fun settlePull(velocity: Float, minimum: Float, close: (() -> Unit)?) {
        val exiting = close != null && image.dismissPull(pull, velocity, minimum)
        val target = if (exiting) image.size.height.toFloat() else 0f
        if (!motion) {
            pull = 0f
            if (exiting) close()
            return
        }
        animation = scope.launch {
            val duration = if (exiting) PaseoMotion.Fade else PaseoMotion.Move
            animate(pull, target, animationSpec = tween(duration)) { value, _ -> pull = value }
            if (exiting) close()
        }
    }

    fun tap(
        point: Offset,
        time: Long,
        config: ViewConfiguration,
        close: (() -> Unit)?,
        toggle: () -> Unit,
    ) {
        if (close != null && zoom.scale == 1f && !image.contains(point, zoom)) {
            stop()
            close()
            return
        }
        if (pendingTap?.isActive == true &&
            time - previousTime in config.doubleTapMinTimeMillis..config.doubleTapTimeoutMillis &&
            (point - previousTap).getDistance() <= config.touchSlop * 4f
        ) {
            zoomTo(if (zoom.scale > 1f) 1f else image.doubleTapZoom, point)
            return
        }
        // Two taps far apart are independent. Don't leave an untracked delayed callback
        // that could switch the next page's controls after this page has been disposed.
        if (pendingTap?.isActive == true) {
            pendingTap?.cancel()
            toggle()
        }
        previousTap = point
        previousTime = time
        pendingTap = scope.launch {
            delay(config.doubleTapTimeoutMillis)
            toggle()
        }
    }
}

private enum class ImageDrag { Undecided, Pan, Pull, Pinch }

/**
 * At fit or when already at the outward edge, horizontal drags belong to
 * HorizontalPager. Once a second finger joins, never hand the remaining finger back.
 */
internal suspend fun PointerInputScope.imageGestures(
    state: ImageGestureState,
    close: State<(() -> Unit)?>,
    menu: State<(() -> Unit)?>,
    pager: PagerState?,
    layout: LayoutDirection,
    toggle: () -> Unit,
) {
    if (!state.image.ready) return
    awaitEachGesture {
        val down = awaitFirstDown()
        state.begin()
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var mode = ImageDrag.Undecided
        var horizontal = false
        var fingers = 1
        var startSpan = 0f
        var anchor = down.position
        var transforming = false
        val canOpen = menu.value != null && state.image.contains(anchor, state.zoom)
        val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        var time = down.uptimeMillis
        while (true) {
            // Only a stationary first finger on the actual bitmap can open the menu.
            val event = if (canOpen && mode == ImageDrag.Undecided) {
                withTimeoutOrNull(deadline - time) { awaitPointerEvent() }
            } else awaitPointerEvent()
            if (event == null) {
                state.stop()
                menu.value?.invoke()
                do {
                    val held = awaitPointerEvent()
                    held.changes.forEach { it.consume() }
                } while (held.changes.any { it.pressed })
                return@awaitEachGesture
            }
            val pressed = event.changes.count { it.pressed }
            val pointer = event.changes.first()
            time = pointer.uptimeMillis
            if (event.changes.any { it.isConsumed }) {
                if (mode == ImageDrag.Pan) state.cancelEdge()
                if (mode == ImageDrag.Pull) state.settlePull(0f, 0f, null)
                if (mode == ImageDrag.Pinch) state.settlePan(Offset.Zero)
                return@awaitEachGesture
            }
            if (pressed == 0) {
                val velocity = tracker.calculateVelocity()
                when (mode) {
                    ImageDrag.Undecided -> {
                        if (pointer.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis &&
                            (pointer.position - anchor).getDistance() < slop &&
                            !pointer.isOutOfBounds(size, extendedTouchPadding)
                        ) {
                            pointer.consume()
                            state.tap(pointer.position, pointer.uptimeMillis, viewConfiguration, close.value, toggle)
                        }
                    }
                    ImageDrag.Pinch -> state.settlePan(Offset.Zero)
                    ImageDrag.Pan -> state.settlePan(Offset(velocity.x, velocity.y))
                    ImageDrag.Pull -> state.settlePull(velocity.y, 48.dp.toPx(), close.value)
                }
                break
            }

            if (pressed != fingers) {
                state.stop()
                mode = ImageDrag.Pinch
                state.pull = 0f
                fingers = pressed
                // calculateCentroid intentionally ignores pointers just added/removed.
                // Establish the new baseline from the next stable sample instead.
                startSpan = 0f
                transforming = false
                event.changes.forEach { it.consume() }
                continue
            }
            if (mode == ImageDrag.Pinch) {
                val focus = event.calculateCentroid(useCurrent = false)
                if (!transforming && pressed >= 2) {
                    if (startSpan == 0f) {
                        startSpan = event.calculateCentroidSize(useCurrent = false)
                        anchor = focus
                    }
                    val span = event.calculateCentroidSize()
                    val pan = event.calculateCentroid() - anchor
                    if (startSpan > 0f && (abs(span - startSpan) > slop ||
                        (state.zoom.scale > 1f && pan.getDistance() > slop))) {
                        transforming = true
                        state.move(anchor, span / startSpan, pan)
                    }
                } else if (transforming || state.zoom.scale > 1f) {
                    state.move(focus, event.calculateZoom(), event.calculatePan())
                }
                event.changes.forEach { it.consume() }
                continue
            }
            tracker.addPosition(pointer.uptimeMillis, pointer.position)
            val delta = pointer.position - anchor
            if (mode == ImageDrag.Undecided) {
                if (delta.getDistance() <= slop) continue
                state.stop()
                horizontal = abs(delta.x) > abs(delta.y)
                mode = when {
                    horizontal && pager != null && state.image.atEdge(state.zoom, delta.x) ->
                        return@awaitEachGesture
                    state.zoom.scale > 1f -> ImageDrag.Pan
                    close.value != null && delta.y > abs(delta.x) -> ImageDrag.Pull
                    else -> return@awaitEachGesture
                }
            }
            if (mode == ImageDrag.Pull) state.pull = (delta.y - slop).coerceAtLeast(0f)
            else state.pan(pointer.positionChange(), if (horizontal) pager else null, layout, slop)
            pointer.consume()
        }
    }
}
