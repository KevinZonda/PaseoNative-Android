package com.kevinzonda.paseo.design

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.itos.coui.motion.*
import com.kevinzonda.paseo.id

@Composable
internal fun FloatingVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    edge: Alignment.Vertical = Alignment.Bottom,
    content: @Composable () -> Unit,
) {
    val motion = LocalMotion.current
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = visible
    val direction = when (edge) {
        Alignment.Top -> -1
        Alignment.Bottom -> 1
        else -> 0
    }
    // Keep the outgoing frame visible without leaving its actions live.
    val inactive = if (visible) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
        awaitEachGesture { awaitFirstDown(pass = PointerEventPass.Initial).consume() }
    }
    AnimatedVisibility(
        visibleState = shown,
        modifier = modifier.then(inactive),
        enter = if (motion) fadeIn(tween(PaseoMotion.Fade)) +
            scaleIn(spring(dampingRatio = .8f, stiffness = 520f), initialScale = if (direction == 0) .78f else .94f) +
            slideInVertically(tween(PaseoMotion.Move)) { direction * it / 4 }
        else EnterTransition.None,
        exit = if (motion) fadeOut(tween(PaseoMotion.Fade)) +
            scaleOut(tween(PaseoMotion.Fade), targetScale = if (direction == 0) .82f else .94f) +
            slideOutVertically(tween(PaseoMotion.Fade)) { direction * it / 4 }
        else ExitTransition.None,
    ) { content() }
}

@Composable
internal fun FloatingAction(
    icon: ImageVector,
    label: String,
    surface: Modifier,
    tint: Color = ink,
    click: () -> Unit,
) {
    Box(
        Modifier.floatingClick(click = click).then(surface).size(44.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(22.dp), tint)
    }
}

@Composable
internal fun Modifier.floatingClick(
    enabled: Boolean = true,
    label: String? = null,
    click: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val held by source.collectIsPressedAsState()
    return clickable(source, indication = null, enabled = enabled, onClickLabel = label,
        role = Role.Button, onClick = click)
        .cancelClickOnDrag()
        .floatingMotion(enabled && LocalMotion.current)
        .alpha(if (held) .84f else 1f)
}

internal fun Modifier.cancelClickOnDrag(): Modifier = pointerInput(Unit) {
    // Cancel a drag that finishes over its starting button. Leave moves
    // unconsumed so the horizontal scroller can still take ownership.
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var dragged = false
        do {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop)
                dragged = true
            if (dragged && !change.pressed) change.consume()
        } while (change.pressed)
    }
}

// COUI Button owns drags by default. Use the same springs but let the parent
// claim horizontal moves, and cancel the deformation when scrolling takes over.
@Composable
internal fun Modifier.floatingMotion(enabled: Boolean): Modifier {
    if (!enabled) return this
    val touch = rememberCouiTouchMotion(expanded = true)
    val press = rememberCouiPressMotion()
    return couiTouchMotion(touch, expanded = true)
        .couiPressMotion(press, cancelOnConsumedMove = true)
        .pointerInput(touch) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.changes.any { it.pressed && it.isConsumed && it.position != it.previousPosition })
                        touch.release(Offset.Zero)
                }
            }
        }
        .graphicsLayer {
            translationX = touch.translationX.value
            translationY = touch.translationY.value
            scaleX = touch.scaleX.value + press.scale.value - 1f
            scaleY = touch.scaleY.value + press.scale.value - 1f
        }
}
