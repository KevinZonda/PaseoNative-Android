package com.kevinzonda.paseo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.*
import com.kevinzonda.paseo.navigation.TabletWorkspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Keep the committed width (and the user's preference) unchanged through a
// drag. A cancelled gesture never needs to reflow Markdown or write to disk.
@Stable
internal class TabletSessionMotion(
    private val workspace: TabletWorkspace,
    private val scope: CoroutineScope,
    private val drawer: SidePanelState,
) {
    private var generation = 0L
    private var settling: Job? = null
    private var position by mutableFloatStateOf(0f)
    private var destination: Boolean? = null
    var moving by mutableStateOf(false)
        private set

    val fraction: Float
        get() = if (moving) position else if (workspace.collapsed) 0f else 1f

    fun begin(): Long {
        settling?.cancel()
        destination = null
        position = fraction
        moving = true
        return ++generation
    }

    fun drag(token: Long, fraction: Float) {
        if (token == generation) position = fraction.coerceIn(0f, 1f)
    }

    fun toggle() {
        val open = destination?.not() ?: workspace.collapsed
        finish(begin(), open, 0f)
    }

    fun cancel(token: Long) = finish(token, !workspace.collapsed, 0f)

    fun finish(token: Long, open: Boolean, velocity: Float) {
        if (token != generation) return
        val end = if (open) 1f else 0f
        destination = open
        settling = scope.launch {
            if (drawer.motion && position != end) {
                animate(position, end, velocity.coerceIn(-6f, 6f), spring(1f, 560f, .001f)) { x, _ ->
                    drag(token, x)
                }
            }
            if (token == generation) {
                if (workspace.collapsed == open) workspace.collapse(!open)
                moving = false
                destination = null
            }
        }
    }
}

@Composable
internal fun rememberTabletSessionMotion(
    workspace: TabletWorkspace,
    drawer: SidePanelState,
): TabletSessionMotion = key(workspace, drawer) {
    // Disposing this branch (e.g. at a folding hinge or a width breakpoint)
    // cancels the animation before a stale target can be persisted.
    val scope = rememberCoroutineScope()
    remember { TabletSessionMotion(workspace, scope, drawer) }
}
