package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.navigation.islandMotion
import com.kevinzonda.paseo.ui

// wrapContentWidth resolves alignment during placement. Sliding the button should only place it again.
@Composable
internal fun rememberJumpAlignment(bias: State<Float>): Alignment.Horizontal = remember(bias) {
    Alignment.Horizontal { size, space, direction ->
        BiasAlignment.Horizontal(bias.value).align(size, space, direction)
    }
}

// Keep the surface mounted through exit, but stop accepting taps as soon as the list is at rest.
@Composable
internal fun JumpToLatestButton(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    label: String = ui("回到底部"),
    tint: Color = ink,
    backdrop: CouiBackdrop? = null,
    glass: Int = 0,
    pendingCount: Int = 0,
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
        val pending = pendingCount > 0
        val pendingLabel = if (pending) ui("待处理 {0}", displayCount(pendingCount)) else null
        val compactCount = if (pendingCount > 99) "99+" else pendingCount.toString()
        val surface = when {
            backdrop == null -> Modifier.size(44.dp).background(palette.surfaceVariant, CircleShape)
            pending -> Modifier.heightIn(min = 46.dp).glassButton(backdrop, glass)
            else -> Modifier.size(46.dp).glass(backdrop, 23.dp, glass)
        }
        val action = if (onClick == null) Modifier.clearAndSetSemantics {}
            else Modifier.clickable(source, indication = null, role = Role.Button, onClick = onClick,
                onClickLabel = if (pending) ui("跳到最早的待处理请求") else null)
        val announcement = when {
            onClick == null -> Modifier
            pendingLabel == null -> Modifier.semantics { contentDescription = label }
            else -> Modifier.clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = pendingLabel
            }
        }
        // One transform for both the background and the arrow. Avoid a second icon-only spring.
        Box(
            Modifier.islandMotion().then(surface).then(action).then(announcement),
            contentAlignment = Alignment.Center,
        ) {
            val feedback = Modifier.graphicsLayer { alpha = if (pressed) .84f else 1f }
            if (pendingLabel == null) {
                Icon(I.ArrowDownward, null, Modifier.size(22.dp).then(feedback), tint)
            } else if (backdrop != null) {
                Row(feedback.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val short = LocalDensity.current.fontScale > 1.3f
                    Text(if (short) compactCount else pendingLabel, color = accent,
                        fontSize = 13.sp, maxLines = 1, fontWeight = FontWeight.Medium)
                    Icon(I.ArrowDownward, null, Modifier.size(18.dp), accent)
                }
            } else {
                // Landscape keyboard strip has a fixed 44 dp target. Keep the editor's width.
                Column(feedback, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(compactCount, color = accent,
                        fontSize = 12.sp, lineHeight = 14.sp, maxLines = 1, fontWeight = FontWeight.Bold)
                    Icon(I.ArrowDownward, null, Modifier.size(17.dp), accent)
                }
            }
        }
    }
}
