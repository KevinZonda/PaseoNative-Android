package com.kevinzonda.paseo

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Stable
internal class SidePanelState(initial: Boolean) {
    val anchor = AnchoredDraggableState(initial)
    var motion = true
    val isOpen by derivedStateOf { anchor.targetValue || anchor.currentValue || anchor.offset > 0f }

    suspend fun open() = moveTo(true)

    suspend fun close() = moveTo(false)

    private suspend fun moveTo(target: Boolean) {
        if (motion)
            anchor.animateTo(target, tween(if (target) 285 else 220, easing = FastOutSlowInEasing))
        else anchor.snapTo(target)
    }
}

@Composable
internal fun rememberSidePanel(): SidePanelState {
    val state =
        rememberSaveable(
            saver =
                androidx.compose.runtime.saveable.Saver(
                    save = { value: SidePanelState -> value.anchor.targetValue },
                    restore = { SidePanelState(it) },
                )
        ) {
            SidePanelState(false)
        }
    val motion = LocalMotion.current
    SideEffect { state.motion = motion }
    return state
}

@Composable
internal fun SidePanel(
    drawerContent: @Composable () -> Unit,
    drawerState: SidePanelState,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { scope.launch { drawerState.close() } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = minOf(maxWidth * .89f, 410.dp)
        val px = with(androidx.compose.ui.platform.LocalDensity.current) { width.toPx() }
        val drag = drawerState.anchor
        val anchors =
            remember(px) {
                DraggableAnchors {
                    false at 0f
                    true at px
                }
            }
        SideEffect { drag.updateAnchors(anchors, drag.targetValue) }
        val fling =
            AnchoredDraggableDefaults.flingBehavior(
                state = drag,
                positionalThreshold = { it * .45f },
                animationSpec = if (LocalMotion.current) tween(220) else snap(),
            )
        val open = drawerState.isOpen
        Box(
            Modifier.fillMaxSize()
                .anchoredDraggable(drag, Orientation.Horizontal, flingBehavior = fling)
        ) {
            Box(if (open) Modifier.clearAndSetSemantics {} else Modifier) { content() }
            if (open) {
                Box(
                    Modifier.fillMaxSize()
                        .drawBehind {
                            drawRect(
                                Color.Black.copy(
                                    alpha = .46f * (drag.requireOffset() / px).coerceIn(0f, 1f)
                                )
                            )
                        }
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            onClickLabel = "关闭侧栏",
                            onClick = close,
                        )
                        .semantics { contentDescription = "关闭侧栏" }
                )
                Box(
                    Modifier.width(width)
                        .fillMaxHeight()
                        .offset { IntOffset((drag.requireOffset() - px).roundToInt(), 0) }
                        .graphicsLayer {
                            shape = CouiShape(26.dp)
                            clip = true
                        }
                        .semantics {
                            paneTitle = "工作区与会话"
                            dismiss {
                                close()
                                true
                            }
                        }
                ) {
                    drawerContent()
                }
            }
        }
    }
}
