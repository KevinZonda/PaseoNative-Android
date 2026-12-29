package com.kevinzonda.paseo.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.effect.*
import com.kevinzonda.paseo.design.*

// The compact editor hides the dock. Task subscriptions and open sheets sit
// outside the visual slots and must stay mounted while the keyboard is up.
internal val LocalTaskDockVisible = compositionLocalOf { true }

// Keep the last non-empty label while closing. Animate the occupied width, so
// the other controls on the same horizontally scrolling row also move with it.
@Composable
internal fun <T : Any> TaskDockSlot(
    item: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    if (!LocalTaskDockVisible.current) return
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
    // Measuring an empty row would clamp the remembered scroll position to zero.
    val viewport = if (LocalTaskDockVisible.current)
        Modifier.horizontalScroll(scroll, enabled = scroll.maxValue > 0)
    else Modifier
    Row(
        // Keep the viewport steady while the last slot expands or shrinks.
        Modifier.fillMaxWidth()
            .then(viewport)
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
    val pressed by source.collectIsPressedAsState()
    val tint = ink.copy(alpha = .10f)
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
            .cancelClickOnDrag()
            .floatingMotion(motion)
            .glassButton(backdrop, glass)
            .clip(shape)
            .runningGlow(running)
            .drawWithContent {
                drawContent()
                drawLight?.invoke(this)
                if (!motion && pressed) drawRect(tint)
            }
            .couiButtonFeedback(dark, source, pressFeedback = motion && glass == 0)
            .then(if (motion) Modifier.animateContentSize(tween(PaseoMotion.Move)) else Modifier)
            .padding(CouiButtonDefaults.contentPadding),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
