package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop

// Keep the surface mounted through exit, but stop accepting taps as soon as the list is at rest.
@Composable
internal fun JumpToLatestButton(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    label: String = ui("回到底部"),
    tint: Color = ink,
    backdrop: CouiBackdrop? = null,
    glass: Int = 0,
) {
    val motion = LocalMotion.current
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = onClick != null
    AnimatedVisibility(
        visibleState = shown,
        modifier = modifier,
        enter = if (motion) fadeIn(tween(PaseoMotion.Fade)) +
            scaleIn(spring(dampingRatio = .72f, stiffness = 480f), initialScale = .72f) +
            slideInVertically(tween(PaseoMotion.Move)) { it / 3 }
        else EnterTransition.None,
        exit = if (motion) fadeOut(tween(PaseoMotion.Fade)) +
            scaleOut(tween(PaseoMotion.Fade), targetScale = .76f)
        else ExitTransition.None,
    ) {
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        val surface = if (backdrop != null) Modifier.size(46.dp).glass(backdrop, 23.dp, glass)
            else Modifier.size(44.dp).background(palette.surfaceVariant, CircleShape)
        val action = if (onClick == null) Modifier.clearAndSetSemantics {}
            else Modifier.clickable(source, indication = null, role = Role.Button, onClick = onClick)
        // One transform for both the background and the arrow. Avoid a second icon-only spring.
        Box(
            Modifier.islandMotion().then(surface).then(action),
            contentAlignment = Alignment.Center,
        ) {
            Icon(I.ArrowDownward, label, Modifier.size(22.dp).graphicsLayer {
                alpha = if (pressed) .84f else 1f
            }, tint)
        }
    }
}
