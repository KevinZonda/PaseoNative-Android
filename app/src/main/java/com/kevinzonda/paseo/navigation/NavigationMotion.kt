package com.kevinzonda.paseo.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.PaseoMotion

private val rowMove = tween<IntOffset>(PaseoMotion.Move, delayMillis = 32)
private val rowEnter = tween<Float>(PaseoMotion.Fade, delayMillis = PaseoMotion.Move - PaseoMotion.Fade)
private val rowExit = tween<Float>(PaseoMotion.Fade / 3)

// Keep the tree flat and lazy. Siblings move as keyed rows, with a short head start
// before new text appears. Normal scrolling doesn't trigger an insertion animation.
@Composable
internal fun Modifier.navigationRow(
    scope: LazyItemScope,
    closing: AnimationState<Float, AnimationVector1D>? = null,
): Modifier {
    if (!LocalMotion.current) return this
    val animated = with(scope) {
        this@navigationRow.animateItem(rowEnter, rowMove, if (closing == null) rowExit else null)
    }
    return if (closing == null) animated else animated.graphicsLayer { alpha = closing.value }
}

// Details inside a single row (quota, commit) have no independent LazyColumn keys.
@Composable
internal fun NavigationDetails(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (!LocalMotion.current) {
        if (visible) Column(content = content)
        return
    }
    AnimatedVisibility(
        visible,
        enter = expandVertically(tween(PaseoMotion.Resize), expandFrom = Alignment.Top) + fadeIn(rowEnter),
        exit = shrinkVertically(tween(PaseoMotion.Resize), shrinkTowards = Alignment.Top) + fadeOut(rowExit),
    ) { Column(content = content) }
}
