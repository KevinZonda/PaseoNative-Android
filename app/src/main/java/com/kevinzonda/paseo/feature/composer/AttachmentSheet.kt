package com.kevinzonda.paseo.feature.composer

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogWindowProvider
import com.itos.coui.backdrop.*
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.ui
import kotlin.math.roundToInt
import kotlinx.coroutines.*

// Height is shared by the handle and the scrollable gallery. The list consumes upward
// drags only once fully expanded, and yields downward drags only at its own top.
private class SheetMotion(
    val max: Float,
    val half: Float,
    val scope: CoroutineScope,
    val animate: Boolean,
) {
    var height by mutableFloatStateOf(0f)
    var dragging = false
    private var job: Job? = null

    fun adjust(delta: Float): Float {
        job?.cancel()
        val before = height
        height = (height - delta).coerceIn(0f, max)
        dragging = true
        return before - height
    }

    fun move(target: Float, end: () -> Unit = {}) {
        dragging = false
        job?.cancel()
        job = scope.launch {
            if (animate)
                androidx.compose.animation.core.animate(
                    height,
                    target,
                    animationSpec =
                        if (target == 0f) tween(180)
                        else spring(dampingRatio = .88f, stiffness = 440f),
                ) { value, _ ->
                    height = value.coerceIn(0f, max)
                }
            height = target
            end()
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

@Composable
internal fun AttachmentSheet(
    closing: Boolean,
    locked: Boolean,
    close: () -> Unit,
    afterClose: () -> Unit,
    body: @Composable (Boolean, () -> Unit, Modifier, CouiBackdrop) -> Unit,
) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.setDimAmount(0f)
        onDispose {}
    }
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val backdrop = rememberCouiBackdrop()
    val currentClose by rememberUpdatedState(close)
    val currentEnd by rememberUpdatedState(afterClose)
    val disabled by rememberUpdatedState(locked || closing)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val safe = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val max = (constraints.maxHeight - safe.getTop(density)).toFloat().coerceAtLeast(1f)
        val half = maxOf(.575f * max, with(density) { 360.dp.toPx() }).coerceAtMost(max)
        val state = remember(max, half, motion) { SheetMotion(max, half, scope, motion) }
        DisposableEffect(state) { onDispose { state.cancel() } }
        fun settle(full: Boolean) {
            if (disabled) return
            expanded = full
            state.move(if (full) max else half)
        }
        fun release(velocity: Float) {
            if (disabled || !state.dragging) return
            val projected = state.height - velocity * .13f
            if (projected < half * .72f) currentClose() else settle(projected >= (half + max) * .5f)
        }
        LaunchedEffect(state, closing) {
            if (closing) state.move(0f) { currentEnd() }
            else state.move(if (expanded) max else half)
        }
        PredictiveAttachmentBack(!disabled, state, currentClose)
        val connection =
            remember(state) {
                object : NestedScrollConnection {
                    override fun onPreScroll(
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (
                            !disabled &&
                                source == NestedScrollSource.UserInput &&
                                available.y < 0f &&
                                state.height < max
                        )
                            return Offset(0f, state.adjust(available.y))
                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (!disabled && source == NestedScrollSource.UserInput && available.y > 0f)
                            return Offset(0f, state.adjust(available.y))
                        return Offset.Zero
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (!state.dragging) return Velocity.Zero
                        release(available.y)
                        return if (available.y < 0f && state.height >= max) Velocity.Zero
                        else available
                    }
                }
            }
        val handle =
            Modifier.draggable(
                state = rememberDraggableState { state.adjust(it) },
                orientation = Orientation.Vertical,
                enabled = !disabled,
                onDragStopped = { release(it) },
            )
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = (state.height / half).coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = .34f))
                .clickable(
                    remember { MutableInteractionSource() },
                    null,
                    onClickLabel = ui("关闭附件选择器"),
                    onClick = close,
                )
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(safe)
                .widthIn(max = 580.dp)
                .fillMaxSize()
                .layout { measurable, bounds ->
                    val height =
                        state.height.roundToInt().coerceIn(1, bounds.maxHeight.coerceAtLeast(1))
                    val child =
                        measurable.measure(bounds.copy(minHeight = height, maxHeight = height))
                    layout(bounds.maxWidth, bounds.maxHeight) {
                        child.placeRelative(0, bounds.maxHeight - height)
                    }
                }
                .clip(RoundedCornerShape(
                    topStart = com.itos.coui.sheet.CouiSheetDefaults.cornerRadius,
                    topEnd = com.itos.coui.sheet.CouiSheetDefaults.cornerRadius,
                ))
                .semantics { paneTitle = ui("添加附件") }
                .nestedScroll(connection)
                .clickable(remember { MutableInteractionSource() }, null) {}
        ) {
            body(expanded, { settle(!expanded) }, handle, backdrop)
        }
    }
}

@Composable
private fun PredictiveAttachmentBack(enabled: Boolean, state: SheetMotion, close: () -> Unit) {
    androidx.activity.compose.PredictiveBackHandler(enabled && LocalPageActive.current) { events ->
        val initial = state.height
        try {
            events.collect { event ->
                if (state.animate) {
                    val next = initial * (1f - .55f * event.progress.coerceIn(0f, 1f))
                    state.adjust(state.height - next)
                }
            }
            close()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            state.move(initial)
            throw cancelled
        }
    }
}
