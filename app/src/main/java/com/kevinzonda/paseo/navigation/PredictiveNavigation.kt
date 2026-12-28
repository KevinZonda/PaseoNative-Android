package com.kevinzonda.paseo.navigation

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import com.itos.coui.navigation3.CouiBackPreset
import com.itos.coui.navigation3.PredictiveBackNavDisplay
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.Home
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.motionAllowed
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.id
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// A chat replaces history in the model, but has Home underneath it visually.
internal fun pageStack(history: List<Page>, current: Page): List<Page> = buildList {
    if ((history.firstOrNull() ?: current) != Page.Home) add(Page.Home)
    addAll(history)
    add(current)
}

private data class ScreenKey(val depth: Int, val page: Page) {
    val id = "$depth-${page.name}"
}

internal val LocalPageActive = compositionLocalOf { true }

@Composable
internal fun PageNavigation(m: PaseoModel, motion: Boolean, render: @Composable (Page) -> Unit) {
    val pages = m.navigationPages
    val current = pages.last()
    val split = LocalWorkspaceLayout.current.split
    val saved = rememberSaveableStateHolder()
    val latestRender by rememberUpdatedState(render)
    // Move a live page when the navigation host changes. State saved on disposal
    // alone is too late if the new host composes in the same frame.
    val screens = pages.mapIndexed { depth, page ->
        val screen = ScreenKey(depth, page)
        key(screen) {
            // Retire even a hidden entry if navigation clears the whole stack.
            DisposableEffect(screen) { onDispose { saved.removeState(screen.id) } }
            remember {
                movableContentOf {
                    saved.SaveableStateProvider(screen.id) { latestRender(page) }
                }
            }
        }
    }
    // A workspace tab can point at a different live agent or shell. It must not be opened
    // speculatively: opening it changes subscriptions and acknowledges notifications.
    val tabReturn = (current == Page.NewChat || current == Page.Terminal) && m.tabs.canReturnToTab
    if (!motion || split) {
        BackHandler(current != Page.Home) { m.back() }
        val content = screens.last()
        if (motion && current != Page.Chat && current != Page.Home) {
            key(current) { BackPane(true, m::back, content) }
        } else content()
        return
    }
    val entries = remember(pages) {
        pages.mapIndexed { index, page ->
            val key = ScreenKey(index, page)
            val content = screens[index]
            NavEntry(key, contentKey = key.id) {
                val active = m.page == page && m.navigationPages.lastIndex == index
                CompositionLocalProvider(LocalPageActive provides active) {
                    val isTab = page == Page.NewChat || page == Page.Terminal
                    val back = if (isTab) Modifier.paneBack(active && m.tabs.canReturnToTab, m::back)
                        else Modifier
                    Box(Modifier.fillMaxSize().then(back).background(palette.background)) {
                        content()
                    }
                }
            }
        }
    }
    PredictiveBackNavDisplay(
        entries = entries,
        preset = CouiBackPreset.AOSP,
        backHandlerEnabled = !tabReturn,
        backgroundColor = palette.background,
        contentColor = ink,
        onBack = m::back,
    )
}

// A file is a destination inside the drawer. Its stack must take priority over both
// the parent drawer and the chat while leaving the editor's discard confirmation on top.
@Composable
internal fun FileNavigation(
    path: String?,
    close: () -> Unit,
    preview: @Composable (String) -> Unit,
    browser: @Composable () -> Unit,
) {
    val active = LocalPageActive.current
    val saved = rememberSaveableStateHolder()
    val drawFile by rememberUpdatedState(preview)
    val drawBrowser by rememberUpdatedState(browser)
    val fileContent = remember(path) { movableContentOf { if (path != null) drawFile(path) } }
    val browserContent = remember {
        movableContentOf { saved.SaveableStateProvider("browser") { drawBrowser() } }
    }
    if (!LocalMotion.current) {
        BackHandler(active && path != null, close)
        if (path != null) fileContent() else browserContent()
        return
    }
    val selected by rememberUpdatedState(path)
    val entries = remember(path) {
        buildList<NavEntry<String>> {
            add(NavEntry("") {
                CompositionLocalProvider(LocalPageActive provides (LocalPageActive.current && selected == null)) {
                    Box(Modifier.fillMaxSize().background(palette.background)) { browserContent() }
                }
            })
            if (path != null) add(NavEntry(path) {
                CompositionLocalProvider(LocalPageActive provides (LocalPageActive.current && selected == path)) {
                    Box(Modifier.fillMaxSize().background(palette.background)) { fileContent() }
                }
            })
        }
    }
    PredictiveBackNavDisplay(
        entries = entries,
        preset = CouiBackPreset.AOSP,
        backHandlerEnabled = active,
        backgroundColor = palette.background,
        contentColor = ink,
        onBack = close,
    )
}

@Stable
internal class BackMotion {
    var progress by mutableFloatStateOf(0f)
        private set
    var direction by mutableFloatStateOf(1f)
        private set
    private var settling: Job? = null

    fun update(value: Float, right: Boolean) {
        settling?.cancel()
        settling = null
        direction = if (right) -1f else 1f
        progress = value.coerceIn(0f, 1f)
    }

    fun restore(scope: CoroutineScope) {
        settling?.cancel()
        if (progress == 0f) return
        settling = scope.launch {
            animate(progress, 0f, animationSpec = spring(.92f, 620f)) { value, _ ->
                progress = value.coerceIn(0f, 1f)
            }
            progress = 0f
        }
    }

    fun reset() {
        settling?.cancel()
        progress = 0f
    }
}

// Nested owners get the system gesture before the page. Never change navigation state on
// progress. A cancelled gesture runs its spring in a scope outside the cancelled handler.
@Composable
internal fun BackMotion.HandleBack(
    enabled: Boolean,
    finish: Boolean = false,
    commit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val motionAllowed = LocalMotion.current
    val active = enabled && LocalPageActive.current
    val current by rememberUpdatedState(commit)
    val valid by rememberUpdatedState(active)
    PredictiveBackHandler(enabled = active) { events ->
        try {
            events.collect { event ->
                if (motionAllowed) update(event.progress, event.swipeEdge == BackEventCompat.EDGE_RIGHT)
            }
            if (finish && motionAllowed && progress > 0f) {
                val side = direction < 0
                animate(progress, 1f, animationSpec = tween(115)) { p, _ -> update(p, side) }
            }
            if (valid) current()
        } catch (cancelled: CancellationException) {
            restore(scope)
            throw cancelled
        }
    }
}

@Composable
internal fun BackPane(enabled: Boolean, close: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().paneBack(enabled, close)) { content() }
}

@Composable
internal fun Modifier.paneBack(enabled: Boolean, close: () -> Unit): Modifier {
    val motion = remember { BackMotion() }
    motion.HandleBack(enabled, finish = true) {
        close()
        motion.reset()
    }
    return graphicsLayer {
        val p = motion.progress
        translationX = motion.direction * p * 36.dp.toPx()
        scaleX = 1f - .05f * p
        scaleY = scaleX
        alpha = 1f - p * .35f
        clip = p > 0f
        shape = CouiShape((24f * p).dp)
    }
}
