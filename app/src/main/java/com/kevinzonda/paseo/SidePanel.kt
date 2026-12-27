package com.kevinzonda.paseo

import androidx.activity.compose.PredictiveBackHandler
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import kotlin.math.*
import kotlinx.coroutines.launch

// Signed normalized offset avoids stale pixel anchors after a resize. One drag can
// reveal or hide one panel, never cross through chat into the opposite panel.
internal enum class PanelSide(val sign: Int) {
    Chat(0),
    Sessions(1),
    Files(-1),
}

internal fun panelDestination(
    side: PanelSide,
    closing: Boolean,
    position: Float,
    travel: Float,
    velocityDp: Float,
): PanelSide {
    val direction = side.sign
    val open =
        when {
            velocityDp * direction > 500f -> true
            velocityDp * direction < -500f -> false
            closing -> travel * direction >= -1f / 3 && position * direction >= .5f
            else -> travel * direction > 1f / 3 || position * direction > .5f
        }
    return if (open) side else PanelSide.Chat
}

@Stable
internal class SidePanelState(initial: PanelSide) {
    var target by mutableStateOf(initial)
        private set

    var offset by mutableFloatStateOf(initial.sign.toFloat())
        private set

    val side by derivedStateOf {
        when {
            offset > 0 -> PanelSide.Sessions
            offset < 0 -> PanelSide.Files
            else -> target
        }
    }
    val isOpen by derivedStateOf { side != PanelSide.Chat }
    var motion = true
    private var generation = 0

    suspend fun open() = move(PanelSide.Sessions)

    suspend fun files() = move(PanelSide.Files)

    suspend fun close() = move(PanelSide.Chat)

    fun begin() = ++generation

    fun drag(id: Int, side: PanelSide, value: Float) {
        if (id == generation) offset = (value * side.sign).coerceIn(0f, 1f) * side.sign
    }

    suspend fun move(destination: PanelSide, velocity: Float = 0f, id: Int = generation) {
        if (id != generation) return
        val token = ++generation
        val sign = if (destination == PanelSide.Chat) side.sign else destination.sign
        target = destination
        val end = destination.sign.toFloat()
        if (motion && offset != end) {
            animate(offset, end, velocity.coerceIn(-6f, 6f), spring(.9f, 490f, .001f)) { x, _ ->
                drag(token, if (sign > 0) PanelSide.Sessions else PanelSide.Files, x)
            }
        }
        if (token == generation) offset = end
    }
}

@Composable
internal fun rememberSidePanel(): SidePanelState {
    val state =
        rememberSaveable(
            saver =
                Saver(
                    save = { s: SidePanelState -> s.target.name },
                    restore = { SidePanelState(PanelSide.valueOf(it)) },
                )
        ) {
            SidePanelState(PanelSide.Chat)
        }
    val motion = LocalMotion.current
    SideEffect { state.motion = motion }
    return state
}

// Record exclusions without consuming the tap or the child's gesture. This is also
// needed at the end of a horizontal scroller where no more delta can be consumed.
private class PanelExclusion {
    var down: PointerId? = null
}

private val LocalPanelExclusion = staticCompositionLocalOf<PanelExclusion?> { null }

@Composable
internal fun Modifier.keepPanelStill(): Modifier {
    val exclusion = LocalPanelExclusion.current ?: return this
    return pointerInput(exclusion) {
        awaitEachGesture {
            exclusion.down = awaitFirstDown(false, PointerEventPass.Initial).id
        }
    }
}

@Composable
private fun Modifier.panelGestures(
    state: SidePanelState,
    left: Float,
    right: Float,
    exclusion: PanelExclusion,
    filesEnabled: Boolean,
): Modifier {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val edge = WindowInsets.systemGestures
    val start = edge.getLeft(density, LayoutDirection.Ltr)
    val end = edge.getRight(density, LayoutDirection.Ltr)
    val bottom = edge.getBottom(density)
    return pointerInput(state, left, right, start, end, bottom, filesEnabled) {
        val slop = max(15.dp.toPx(), viewConfiguration.touchSlop)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (
                down.type != PointerType.Touch ||
                    exclusion.down == down.id ||
                    down.position.x < start ||
                    down.position.x >= size.width - end ||
                    down.position.y >= size.height - bottom
            )
                return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var side = PanelSide.Chat
            var origin = 0f
            var width = 0f
            var token = 0
            var travel = 0f
            var cancelled = true
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    if (!change.pressed) {
                        cancelled = false
                        break
                    }
                    val delta = change.position - down.position
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (side == PanelSide.Chat) {
                        if (
                            abs(delta.y) > 10.dp.toPx() && abs(delta.y) >= abs(delta.x) ||
                                change.uptimeMillis - down.uptimeMillis >=
                                    viewConfiguration.longPressTimeoutMillis
                        )
                            break
                        if (abs(delta.x) < slop) continue
                        side =
                            when {
                                state.isOpen -> state.side
                                delta.x > 0 -> PanelSide.Sessions
                                filesEnabled -> PanelSide.Files
                                else -> break
                            }
                        origin = state.offset
                        width = if (side == PanelSide.Sessions) left else right
                        token = state.begin()
                    }
                    change.consume()
                    travel = delta.x / width
                    state.drag(token, side, origin + travel)
                }
            } finally {
                if (side != PanelSide.Chat) {
                    val velocity = if (cancelled) 0f else tracker.calculateVelocity().x
                    val target =
                        if (cancelled) state.target
                        else
                            panelDestination(
                                side,
                                abs(origin) > .5f,
                                state.offset,
                                travel,
                                velocity / density.density,
                            )
                    scope.launch { state.move(target, velocity / width, token) }
                }
            }
        }
    }
}

@Composable
internal fun SidePanel(
    drawerContent: @Composable () -> Unit,
    drawerState: SidePanelState,
    filesContent: @Composable () -> Unit,
    filesEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val layout = LocalWorkspaceLayout.current
    val enlarged = rememberSaveable { mutableStateOf(false) }
    val editor = remember { mutableStateOf(false) }
    val savedNavigation = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val close: () -> Unit = { scope.launch { drawerState.close() } }
    val exclusion = remember { PanelExclusion() }
    LaunchedEffect(drawerState.target) {
        if (!layout.split && drawerState.target != PanelSide.Chat) focus.clearFocus()
        if (drawerState.target != PanelSide.Files) enlarged.value = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val left = minOf(maxWidth * .89f, 410.dp)
        val wide = layout.split
        val modal = !wide && drawerState.isOpen
        val files = drawerState.side == PanelSide.Files
        val expanded = files && wide && enlarged.value
        val right = layout.fileWidth(maxWidth.value.toInt(), expanded).dp
        val start = if (expanded) 0.dp else layout.sessionsWidth(files).dp
        val end = if (files && wide) right * abs(drawerState.offset) else 0.dp
        val density = LocalDensity.current
        val leftPx = with(density) { left.toPx() }
        val rightPx = with(density) { right.toPx() }
        val locked = editor.value && files
        val gesture = if (wide || locked) Modifier else
            Modifier.panelGestures(drawerState, leftPx, rightPx, exclusion, filesEnabled)
        LaunchedEffect(wide, filesEnabled) {
            if (!filesEnabled && drawerState.target == PanelSide.Files) drawerState.close()
            if (wide && drawerState.target == PanelSide.Sessions) drawerState.close()
        }
        CompositionLocalProvider(LocalPanelExclusion provides exclusion) {
            Box(Modifier.fillMaxSize().then(gesture)) {
                Box(
                    Modifier.fillMaxSize().padding(start = start, end = end)
                        .then(if (modal || locked) Modifier.clearAndSetSemantics {} else Modifier)
                ) { content() }
                // Register before the editor so unsaved changes get the first Back event.
                PredictiveBackHandler(LocalPageActive.current && (modal || files)) { events ->
                    val side = drawerState.side
                    val origin = drawerState.offset
                    val token = drawerState.begin()
                    try {
                        events.collect { event ->
                            if (drawerState.motion) {
                                drawerState.drag(token, side, origin * (1f - event.progress.coerceIn(0f, .98f)))
                            }
                        }
                        scope.launch { drawerState.move(PanelSide.Chat, id = token) }
                    } catch (cancelled: CancellationException) {
                        scope.launch { drawerState.move(side, id = token) }
                        throw cancelled
                    }
                }
                if (modal) {
                    Box(
                        Modifier.fillMaxSize()
                            .drawBehind {
                                drawRect(Color.Black.copy(alpha = .46f * abs(drawerState.offset)))
                            }
                            .then(if (locked) Modifier.clearAndSetSemantics {}
                                else Modifier.semantics { contentDescription = ui("关闭侧栏") })
                            .clickable(
                                interactionSource = null, indication = null,
                                onClickLabel = if (locked) null else ui("关闭侧栏"),
                                onClick = { if (!locked) close() },
                            )
                    )
                }
                if (start > 0.dp || modal && !files) {
                    val position = if (wide) Modifier.width(start).align(Alignment.CenterStart)
                    else Modifier.width(left).align(AbsoluteAlignment.CenterLeft)
                        .absoluteOffset { IntOffset(((drawerState.offset - 1) * leftPx).roundToInt(), 0) }
                        .graphicsLayer { shape = CouiShape(26.dp); clip = true }
                    Box(position.fillMaxHeight().semantics {
                        paneTitle = ui("工作区与会话")
                        if (!wide) dismiss { close(); true }
                    }.then(if (locked) Modifier.clearAndSetSemantics {} else Modifier)) {
                        savedNavigation.SaveableStateProvider("sessions") { drawerContent() }
                        if (wide) PaneRule(Modifier.align(Alignment.CenterEnd))
                    }
                }
                // A file editor owns focus until its existing save/discard flow completes.
                if (wide && locked) Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = .20f))
                        .clickable(interactionSource = null, indication = null) {}
                        .clearAndSetSemantics {}
                )
                if (files) {
                    val position = if (wide) Modifier.align(Alignment.CenterEnd)
                        .absoluteOffset { IntOffset(((drawerState.offset + 1) * rightPx).roundToInt(), 0) }
                    else Modifier.align(AbsoluteAlignment.CenterRight)
                        .absoluteOffset { IntOffset(((drawerState.offset + 1) * rightPx).roundToInt(), 0) }
                        .graphicsLayer {
                            shape = CouiShape(if (right == this@BoxWithConstraints.maxWidth) 0.dp else 26.dp)
                            clip = true
                        }
                    Box(position.width(right).fillMaxHeight().semantics {
                        paneTitle = ui("文件与改动")
                        if (!locked) dismiss { close(); true }
                    }) {
                        CompositionLocalProvider(
                            LocalExpandPanel provides if (wide) enlarged else null,
                            LocalPanelEditor provides editor,
                        ) { filesContent() }
                        if (wide) PaneRule(Modifier.align(Alignment.CenterStart))
                    }
                }
            }
        }
    }
}
