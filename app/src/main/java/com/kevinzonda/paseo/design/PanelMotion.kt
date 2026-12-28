package com.kevinzonda.paseo.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import com.kevinzonda.paseo.navigation.BackMotion
import com.kevinzonda.paseo.navigation.LocalPageActive
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

internal val LocalSheetBack = compositionLocalOf<BackMotion?> { null }

// The sheet supplies the rounded clip and the scroll owner. Keep the actual child constraints
// stable while interpolating its outer height. Lazy lists never get a second probe measurement.
@Composable
internal fun Modifier.sheetBodyHeight(back: BackMotion, visible: Boolean): Modifier {
    if (!LocalMotion.current) return this
    val window = LocalWindowInfo.current.containerSize
    val limit = window.height.coerceAtLeast(1)
    var target by remember(window) { mutableIntStateOf(-1) }
    var height by remember(window) { mutableIntStateOf(-1) }
    val showing by rememberUpdatedState(visible)
    LaunchedEffect(back, window) {
        snapshotFlow { if (showing && back.progress == 0f) target else -1 }
            .collectLatest { next ->
                // During a back gesture, hold the current height. Resume from here on cancellation.
                if (next < 0 || next == height) return@collectLatest
                // COUI measures scrollable content with unbounded height. Skip off-screen travel
                // and restore the full content height so its scroll range remains correct.
                val from = height.coerceAtMost(limit)
                val to = next.coerceAtMost(limit)
                if (from != to) {
                    animate(from.toFloat(), to.toFloat(), animationSpec = tween(PaseoMotion.Resize)) { h, _ ->
                        height = h.roundToInt()
                    }
                }
                height = next
            }
    }
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val frame = if (height < 0) child.height else height
        layout(child.width, constraints.constrainHeight(frame)) { child.placeRelative(0, 0) }
    }.onSizeChanged {
        if (height < 0) height = it.height
        target = it.height
    }
}

// Mount only the newly loaded result. Crossfading a stale tree would keep its click handlers,
// subscriptions and effects alive. Keep text legible and hit targets stationary from frame one.
@Composable
internal fun LoadedResult(spacing: Dp, body: @Composable () -> Unit) {
    val back = LocalSheetBack.current
    val animate = LocalMotion.current && LocalPageActive.current
    val opacity = remember { Animatable(if (animate && (back?.progress ?: 0f) == 0f) .72f else 1f) }
    LaunchedEffect(animate) {
        if (animate) opacity.animateTo(1f, tween(PaseoMotion.Fade)) else opacity.snapTo(1f)
    }
    Column(
        Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            alpha = if (animate && (back?.progress ?: 0f) == 0f) opacity.value else 1f
        },
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) { body() }
}
