package com.kevinzonda.paseo.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.design.LocalActivityPaused
import com.kevinzonda.paseo.design.LocalDark
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui
import kotlin.math.*
import kotlinx.coroutines.CancellationException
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

    internal var onFiles: (() -> Unit)? = null
    internal var onClosed: (() -> Unit)? = null
    suspend fun files() {
        onFiles?.invoke()
        move(PanelSide.Files)
    }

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
        if (token == generation) {
            offset = end
            if (destination == PanelSide.Chat) onClosed?.invoke()
        }
    }
}

@Composable
internal fun rememberSidePanel(
    workspace: TabletWorkspace? = null,
    owner: Pair<String?, String>? = null,
): SidePanelState {
    // A tablet inspector becomes a modal drawer when rotation narrows the window.
    val restoreFiles = owner != null && workspace?.filesOwner == owner
    val state =
        rememberSaveable(
            saver =
                Saver(
                    save = { s: SidePanelState -> s.target.name },
                    restore = { SidePanelState(PanelSide.valueOf(it)) },
                )
        ) {
            SidePanelState(if (restoreFiles) PanelSide.Files else PanelSide.Chat)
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

// Drawers without speculative preparation still expire on a short timer.
@Composable
private fun rememberRecentDrawer(shown: Boolean): Boolean {
    var recent by remember { mutableStateOf(shown) }
    LaunchedEffect(shown) {
        if (shown) recent = true
        else if (recent) {
            kotlinx.coroutines.delay(10_000)
            recent = false
        }
    }
    return shown || recent
}

@Composable
internal fun SidePanel(
    drawerContent: @Composable () -> Unit,
    drawerState: SidePanelState,
    filesContent: @Composable () -> Unit,
    filesEnabled: Boolean = true,
    prepareSessions: (suspend () -> Unit)? = null,
    workspace: TabletWorkspace? = null,
    owner: Pair<String?, String>? = null,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val layout = LocalWorkspaceLayout.current
    val enlarged = workspace?.enlarged ?: rememberSaveable { mutableStateOf(false) }
    val tablet = layout.split && workspace != null
    val panels = remember(owner, tablet) {
        TabletPanels(if (tablet && owner != null) workspace.visit(owner) else null)
    }
    DisposableEffect(drawerState, panels, tablet) {
        drawerState.onFiles = if (tablet) ({ panels.show(TabletPaneKind.Files) }) else null
        drawerState.onClosed = if (tablet) panels::closeAll else null
        onDispose {
            drawerState.onFiles = null
            drawerState.onClosed = null
        }
    }
    LaunchedEffect(enlarged.value) { workspace?.saveWidth() }
    // A task can dismiss itself (return to the parent) without pressing the pane close button.
    var openedForDetail by remember(panels) { mutableStateOf(false) }
    LaunchedEffect(panels, panels.selected, tablet) {
        if (tablet && panels.selected != TabletPaneKind.Files) {
            if (drawerState.target != PanelSide.Files) openedForDetail = true
            drawerState.move(PanelSide.Files)
        } else {
            if (tablet && openedForDetail && panels.tabs.size == 1) drawerState.close()
            openedForDetail = false
        }
    }
    val editor = remember { mutableStateOf(false) }
    val savedNavigation = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val close: () -> Unit = { scope.launch { drawerState.close() } }
    val exclusion = remember { PanelExclusion() }
    LaunchedEffect(drawerState.target) {
        if (!layout.split && drawerState.target != PanelSide.Chat) focus.clearFocus()
        if (workspace == null && drawerState.target != PanelSide.Files) enlarged.value = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val left = minOf(maxWidth * .89f, 410.dp)
        val wide = layout.split
        val modal = !wide && drawerState.isOpen
        val files = drawerState.side == PanelSide.Files
        val fixed = layout.hingeGap != null
        val expanded = files && wide && !fixed && enlarged.value
        // When resizing across the three-pane breakpoint, wait for the new width
        // to settle before bringing the navigation column back into view.
        var three by remember { mutableStateOf(layout.inspector > 0) }
        LaunchedEffect(maxWidth, layout.inspector, files) {
            if (!three && files && layout.inspector > 0) kotlinx.coroutines.delay(160)
            three = layout.inspector > 0
        }
        val panes = if (three || layout.inspector == 0) layout else layout.copy(inspector = 0)
        val sizing = LocalTabletSizing.current.takeIf { wide && !fixed }
        val width = maxWidth.value.toInt()
        val extra = fontAllowance(LocalDensity.current.fontScale)
        val leftRange = navigationRange(width, files && panes.inspector > 0, extra)
        val navigation = sizing?.width(TabletColumn.Left, panes.navigation, leftRange) ?: panes.navigation
        val targetStart = when {
            fixed -> if (files) 0.dp else navigation.dp
            expanded || (tablet && workspace.collapsed) || panes.sessionsWidth(files) == 0 -> 0.dp
            else -> navigation.dp
        }
        val rightRange = inspectorRange(width, targetStart.value.toInt(), extra)
        val automatic = if (fixed) navigation else panes.fileWidth(width, expanded)
        val targetRight = if (expanded || sizing == null) automatic.dp
            else sizing.width(TabletColumn.Right, automatic, rightRange).dp
        val resizing = sizing?.dragging != null
        val animate = wide && !fixed && drawerState.motion && !resizing
        val widthSpec: FiniteAnimationSpec<Dp> = if (animate) tween(190) else snap()
        // The divider already followed the finger. Start both animations at the
        // committed widths on release, including a right pane clamped by the left.
        val animatedRight by key(resizing) {
            animateDpAsState(targetRight, if (files && animate) widthSpec else snap(), label = "File pane")
        }
        val right = if (files && animate) animatedRight else targetRight
        // Reveal the larger endpoint through a moving clip. Keep the full width
        // while shrinking too, so file rows and previews only reflow once.
        var previousRight by remember(maxWidth, animate) { mutableStateOf(targetRight) }
        val contentRight = if (files && animate && right != targetRight)
            maxOf(previousRight, targetRight) else targetRight
        if (previousRight != contentRight) SideEffect { previousRight = contentRight }
        // When Files replaces Sessions, slide the two panels together. Independent
        // spring and tween clocks can otherwise squeeze the chat below both endpoints.
        val swap = wide && !fixed && panes.inspector == 0
        val sessionWidth = if (swap && !(tablet && workspace.collapsed)) navigation.dp else targetStart
        // A manual reveal already animated to this endpoint. Only file-pane
        // transitions still need their own session width animation.
        val animatedSessions by key(resizing, workspace?.collapsed) {
            animateDpAsState(sessionWidth, widthSpec, label = "Session pane")
        }
        val sessions = if (animate) animatedSessions else sessionWidth
        val fullyOpen by remember(drawerState) { derivedStateOf { drawerState.offset == -1f } }
        val sliding = files && wide && !fixed && !fullyOpen
        LaunchedEffect(files, tablet, owner, panels.selected) {
            if (workspace != null && owner != null) {
                if (files && panels.selected == TabletPaneKind.Files) {
                    if (tablet) workspace.filesOwner = owner
                } else if (workspace.filesOwner == owner) workspace.filesOwner = null
            }
        }
        val moving = animate && (sessions != sessionWidth || sliding || files && right != targetRight)
        val density = LocalDensity.current
        // Match padding's separate rounding of the two boundaries, even at fractional densities.
        val reserved = with(density) { targetStart.roundToPx() + if (files) targetRight.roundToPx() else 0 }
        var previous by remember(maxWidth, density, animate) { mutableIntStateOf(reserved) }
        val inset = if (moving) maxOf(previous, reserved,
            if (swap && sliding) with(density) { sessionWidth.roundToPx() } else 0) else reserved
        if (previous != inset) SideEffect { previous = inset }
        val chat = if (moving) {
            // Measure the transcript at the narrower endpoint for the entire slide.
            // Centre it between the moving dividers using placement only, so text,
            // the editor and reading anchors do not reflow on each animation frame.
            Modifier.background(if (LocalDark.current) palette.background else palette.surface)
                .padding(end = with(density) { inset.toDp() })
                .offset {
                    val fraction = if (files) -drawerState.offset else 0f
                    val start = if (swap) sessions * (1f - fraction) else sessions
                    IntOffset((inset + start.roundToPx() - (right * fraction).roundToPx()) / 2, 0)
                }
        } else Modifier.padding(
            start = layout.hingeGap?.let { (navigation + it).dp } ?: targetStart,
            end = if (files && wide && !fixed) targetRight else 0.dp,
        )
        val leftPx = with(density) { left.toPx() }
        val rightPx = with(density) { right.toPx() }
        val locked = editor.value && files
        val reveal = if (wide && !fixed && workspace != null && !expanded && panes.sessionsWidth(files) > 0)
            rememberTabletSessionMotion(workspace, drawerState) else null
        val tracking = reveal?.moving == true
        MotionFrameRate {
            tracking || resizing || moving || drawerState.offset != drawerState.target.sign.toFloat()
        }
        val shown = targetStart > 0.dp
        val visible = if (wide) sessions > 0.dp || tracking else modal
        // Keep an already visited viewport instead of expiring it only to
        // immediately recompose and measure it again. No hidden placement.
        val overlay = !wide || reveal != null
        val canPark = overlay && prepareSessions != null && canParkDrawer()
        val retained = when {
            !overlay || files -> false
            prepareSessions == null -> rememberRecentDrawer(visible)
            !canPark -> false
            else -> {
                var visited by remember(drawerState, owner?.first) { mutableStateOf(false) }
                if (visible) SideEffect { visited = true }
                visible || visited
            }
        }
        val warmup = if (canPark && !visible && !files && !retained)
            rememberDrawerWarmup(drawerState, owner?.first, maxHeight.value.toInt(), prepareSessions)
        else null
        val observe = if (warmup != null && !warmup.ready) warmup.observeInput else Modifier
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
        val span = with(density) { navigation.dp.roundToPx() } * direction
        val gesture = when {
            locked -> Modifier
            !wide -> Modifier.panelGestures(drawerState, leftPx, rightPx, exclusion, filesEnabled)
            reveal != null -> Modifier.tabletSessionGestures(
                !resizing && !moving, shown, abs(span), reveal,
            ) { id -> exclusion.down == id }
            else -> Modifier
        }
        val progress: (() -> Float)? = reveal?.let { { it.fraction } }
        val toggle: (() -> Unit)? = when {
            fixed -> close.takeIf { files }
            reveal != null -> reveal::toggle
            wide && workspace != null -> ({
                workspace.collapse(false)
                if (expanded && layout.inspector > 0) enlarged.value = false
                if (files && layout.inspector == 0) close()
            })
            else -> null
        }
        LaunchedEffect(wide, filesEnabled) {
            if (!filesEnabled && drawerState.target == PanelSide.Files) drawerState.close()
            if (wide && drawerState.target == PanelSide.Sessions) drawerState.close()
        }
        CompositionLocalProvider(LocalPanelExclusion provides exclusion) {
            // A winning swipe removes the warmup observer. Keep the gesture
            // node before it so the same pointer stream survives that change.
            Box(Modifier.fillMaxSize().then(gesture).then(observe)
                .then(if (sliding || tracking) Modifier.clipToBounds() else Modifier)) {
                Box(
                    Modifier.fillMaxSize().then(chat)
                        // Keep the transcript's display list across gesture boundaries,
                        // including cancelled drags that never change the chat width.
                        .then(if (reveal != null) Modifier.graphicsLayer {
                            translationX = if (tracking) {
                                val origin = if (shown) 1f else 0f
                                ((reveal.fraction - origin) * span / 2).roundToInt().toFloat()
                            } else 0f
                        } else Modifier)
                        .then(if (modal || locked) Modifier.clearAndSetSemantics {} else Modifier)
                ) {
                    CompositionLocalProvider(
                        LocalTabletPanels provides if (tablet) panels else null,
                        LocalSessionToggle provides toggle,
                        LocalSessionsShown provides shown,
                        LocalSessionReveal provides progress,
                    ) {
                        ChatMotionCoverage(modal, drawerState, leftPx, this@BoxWithConstraints.constraints, content)
                    }
                }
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
                            // One solid rectangle can modulate alpha without a full-screen
                            // offscreen buffer or re-recording its parent's display list.
                            .graphicsLayer {
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                                alpha = .46f * abs(drawerState.offset)
                            }.background(Color.Black)
                            .then(if (locked) Modifier.clearAndSetSemantics {}
                                else Modifier.semantics { contentDescription = ui("关闭侧栏") })
                            .clickable(
                                interactionSource = null, indication = null,
                                onClickLabel = if (locked) null else ui("关闭侧栏"),
                                onClick = { if (!locked) close() },
                            )
                    )
                }
                val showSessions = when {
                    reveal != null -> visible || retained || warmup?.mounted == true
                    wide -> visible && !(fixed && files) && !(swap && files && fullyOpen)
                    else -> !files && (modal || retained || warmup?.mounted == true)
                }
                if (showSessions) {
                    val parked = !visible
                    val position = if (reveal != null && !moving) {
                        Modifier.width(navigation.dp).align(Alignment.CenterStart).graphicsLayer {
                            translationX = ((reveal.fraction - 1f) * span).roundToInt().toFloat()
                            clip = true
                        }
                    } else if (wide) Modifier.width(sessions).align(Alignment.CenterStart).clipToBounds()
                        .then(if (swap && sliding) Modifier.offset {
                            IntOffset((sessions * drawerState.offset).roundToPx(), 0)
                        } else Modifier)
                    else {
                        // A phone drawer only translates. Move the existing clip layer at
                        // whole pixels without placing the entire glass subtree on every drag.
                        Modifier.width(left).align(AbsoluteAlignment.CenterLeft).graphicsLayer {
                            translationX = ((drawerState.offset - 1) * leftPx).roundToInt().toFloat()
                            shape = DrawerClips.panel
                            clip = true
                        }
                    }
                    val accessibility = if (parked || locked) Modifier.clearAndSetSemantics {}
                    else Modifier.semantics {
                        paneTitle = ui("工作区与会话")
                        if (!wide) dismiss { close(); true }
                    }
                    Box(position.fillMaxHeight().then(accessibility).layout { child, bounds ->
                        if (parked) {
                            if (warmup != null && warmup.measure && !warmup.ready) child.measure(bounds)
                            layout(bounds.minWidth, bounds.minHeight) {}
                        } else {
                            val pane = child.measure(bounds)
                            layout(pane.width, pane.height) { pane.place(0, 0) }
                        }
                    }) {
                        // Reveal a full-size drawer instead of squeezing text during each frame.
                        Box(if (wide) Modifier.wrapContentWidth(Alignment.End, unbounded = true)
                            .width(navigation.dp) else Modifier.fillMaxSize()) {
                            // A hidden sidebar must not take Ctrl+F or Back from the file editor.
                            CompositionLocalProvider(
                                LocalPageActive provides (LocalPageActive.current && !locked && !parked),
                                LocalActivityPaused provides parked,
                                LocalDrawerWarmup provides warmup,
                                LocalSessionToggle provides if (wide) toggle else null,
                                LocalSessionsShown provides shown,
                                LocalSessionReveal provides progress,
                            ) {
                                savedNavigation.SaveableStateProvider("sessions") { drawerContent() }
                            }
                        }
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
                    val position = if (fixed) Modifier.align(Alignment.CenterStart)
                    else if (wide) Modifier.align(Alignment.CenterEnd).graphicsLayer {
                        // Reuse the clip layer for translation, preserving logical-end placement.
                        translationX = ((drawerState.offset + 1) * rightPx).roundToInt() * direction
                        clip = true
                    }
                    else {
                        val full = right == this@BoxWithConstraints.maxWidth
                        Modifier.align(AbsoluteAlignment.CenterRight).graphicsLayer {
                            translationX = ((drawerState.offset + 1) * rightPx).roundToInt().toFloat()
                            shape = if (full) RectangleShape else DrawerClips.panel
                            clip = true
                        }
                    }
                    Box(position.width(if (fixed) navigation.dp else right).fillMaxHeight()
                        .then(if (reveal != null) Modifier.keepPanelStill() else Modifier).semantics {
                            paneTitle = ui("文件与改动")
                            if (!locked) dismiss { close(); true }
                        }) {
                        Box(if (wide && !fixed) Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                            .width(contentRight) else Modifier.fillMaxSize()) {
                            CompositionLocalProvider(
                                LocalExpandPanel provides if (wide) enlarged else null,
                                LocalPanelEditor provides editor,
                            ) {
                                if (tablet) TabletPaneBody(panels, enlarged, locked, close, filesContent)
                                else filesContent()
                            }
                        }
                        if (wide) PaneRule(Modifier.align(if (fixed) Alignment.CenterEnd else Alignment.CenterStart))
                    }
                }
                if (sizing != null && !locked && !expanded) {
                    if (shown && !tracking) PaneHandle(sizing, TabletColumn.Left, sessions, leftRange)
                    if (files && fullyOpen)
                        PaneHandle(sizing, TabletColumn.Right, right, rightRange)
                }
            }
        }
    }
}
