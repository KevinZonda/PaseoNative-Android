package com.kevinzonda.paseo.ui

import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

private class Cover(val view: View, val root: IntSize, val opaque: Rect)
private val LocalCover = compositionLocalOf<Cover?> { null }

// Only the settled phone session drawer is reliably opaque. Leave the revealed strip,
// rounded corners, file previews and side-by-side tablet panes running normally.
@Composable
internal fun ChatMotionCoverage(
    modal: Boolean,
    drawer: SidePanelState,
    leftPx: Float,
    constraints: Constraints,
    content: @Composable () -> Unit,
) {
    val open by remember(drawer) {
        derivedStateOf(structuralEqualityPolicy()) { drawer.offset == 1f }
    }
    val cover = if (modal && open) {
        val view = LocalView.current
        val margin = with(LocalDensity.current) { 27.dp.toPx() }
        remember(view, margin, constraints, leftPx) {
            val size = IntSize(constraints.maxWidth, constraints.maxHeight)
            Cover(view, size, Rect(0f, margin, leftPx - 1f, size.height - margin))
        }
    } else null
    CompositionLocalProvider(LocalCover provides cover, content = content)
}

internal class ActivityCoverage(root: IntSize, opaque: Rect) {
    var hidden by mutableStateOf(false)
        private set

    // onGloballyPositioned follows ancestor scrolling but reports the entire node.
    // The animated label can be much narrower than its allocated row slot.
    private var placed: LayoutCoordinates? = null
    val modifier = Modifier.onPlaced { placed = it }.onGloballyPositioned { node ->
        val visual = placed?.takeIf { it.isAttached } ?: node
        val rect = visual.boundsInRoot()
        hidden = visual.findRootCoordinates().size == root && !rect.isEmpty &&
            rect.left >= opaque.left && rect.right <= opaque.right &&
            rect.top >= opaque.top && rect.bottom <= opaque.bottom
    }
}

// No position listener on a normal scrolling transcript. Dialogs inherit composition
// locals, but their indicators live in a different window above the drawer.
@Composable
internal fun activityCoverage(): ActivityCoverage? {
    val cover = LocalCover.current ?: return null
    if (LocalView.current !== cover.view) return null
    return remember(cover) { ActivityCoverage(cover.root, cover.opaque) }
}
