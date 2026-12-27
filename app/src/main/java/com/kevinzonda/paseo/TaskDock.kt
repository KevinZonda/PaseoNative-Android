package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.effect.*
import com.itos.coui.motion.*

// Keep the last non-empty label while closing. Animate the occupied width, so
// the other controls on the same horizontally scrolling row also move with it.
@Composable
internal fun <T : Any> TaskDockSlot(
    item: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        item != null,
        modifier,
        enter = if (motion) fadeIn(tween(PaseoMotion.Fade)) +
            scaleIn(tween(PaseoMotion.Move), initialScale = .88f) +
            expandIn(tween(PaseoMotion.Move), expandFrom = Alignment.BottomStart, clip = false)
        else EnterTransition.None,
        exit = if (motion) fadeOut(tween(PaseoMotion.Fade)) +
            scaleOut(tween(PaseoMotion.Move), targetScale = .88f) +
            shrinkOut(tween(PaseoMotion.Move), shrinkTowards = Alignment.BottomStart, clip = false)
        else ExitTransition.None,
    ) {
        var previous by remember { mutableStateOf(item) }
        if (item != null) SideEffect { previous = item }
        (item ?: previous)?.let { content(it) }
    }
}

// Horizontal scroll clips at its own edges. Keep the shadow gutters inside the
// viewport, including when a single pill is the entire scrollable content.
@Composable
internal fun TaskDockRow(content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    Row(
        // Keep the viewport steady while the last slot expands or shrinks.
        Modifier.fillMaxWidth()
            .horizontalScroll(scroll, enabled = scroll.maxValue > 0)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun TaskDockButton(
    backdrop: CouiBackdrop,
    glass: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    running: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val motion = LocalMotion.current
    val dark = LocalDark.current
    val source = remember { MutableInteractionSource() }
    val (lightInput, drawLight) = rememberCouiSpotlight(
        interactive = motion, dark = dark, preset = SpotlightPreset.OpaqueMedium2,
        cancelOnConsumedMove = true,
    )
    val shape = CouiButtonDefaults.shape
    Row(
        modifier
            .defaultMinSize(minWidth = CouiButtonDefaults.minHeight, minHeight = CouiButtonDefaults.minHeight)
            .then(lightInput)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pointerInput(Unit) {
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
            .dockMotion(motion)
            .glassButton(backdrop, glass)
            .clip(shape)
            .runningGlow(running)
            .drawWithContent {
                drawContent()
                drawLight?.invoke(this)
            }
            .couiButtonFeedback(dark, source, pressFeedback = glass == 0)
            .then(if (motion) Modifier.animateContentSize(tween(PaseoMotion.Move)) else Modifier)
            .padding(CouiButtonDefaults.contentPadding),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// COUI Button owns drags by default. Use the same springs but let the parent
// claim horizontal moves, and cancel the deformation when scrolling takes over.
@Composable
private fun Modifier.dockMotion(enabled: Boolean): Modifier {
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
