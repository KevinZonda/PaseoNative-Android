package com.kevinzonda.paseo.navigation

import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.ui.keepPanelStill

// Null means browsing. An empty query is still a live search with its own viewport.
internal class NavigationSearchState(restored: String? = null) {
    private var text by mutableStateOf(restored)
    val searching get() = text != null
    val query get() = text.orEmpty()
    var focusRequest by mutableIntStateOf(0)
        private set

    fun start() {
        text = query
        focusRequest++
    }

    fun change(value: String) {
        // An outgoing search field can still dispatch edits during its exit animation.
        if (searching) text = value
    }

    fun hide() {
        text = null
    }

    companion object {
        val saver = Saver<NavigationSearchState, String>(
            save = { it.text },
            restore = { NavigationSearchState(it) },
        )
    }
}

@Composable
internal fun rememberNavigationSearch() =
    rememberSaveable(saver = NavigationSearchState.saver) { NavigationSearchState() }

@Composable
internal fun NavigationSearchState.rememberList(
    filter: NavigationFilter,
    split: Boolean,
    active: Boolean,
): LazyListState {
    val focus = LocalFocusManager.current
    // Search results have different item keys. Keep the unfiltered viewport intact.
    val browseList = key(filter) { rememberLazyListState() }
    val searchList = rememberLazyListState()
    BackHandler(active && searching) {
        hide()
        focus.clearFocus()
    }
    if (split && active) {
        // Listen at the window's Compose view so the shortcut also works with chat focused.
        val view = LocalView.current
        DisposableEffect(view, this) {
            val shortcut = View.OnUnhandledKeyEventListener { _, event ->
                if (event.keyCode != KeyEvent.KEYCODE_F || !event.hasModifiers(KeyEvent.META_CTRL_ON)) {
                    false
                } else {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) start()
                    true
                }
            }
            view.addOnUnhandledKeyEventListener(shortcut)
            onDispose { view.removeOnUnhandledKeyEventListener(shortcut) }
        }
    }
    LaunchedEffect(searching, filter, query) {
        if (searching) searchList.scrollToItem(0)
    }
    return if (searching) searchList else browseList
}

@Composable
internal fun NavigationSearchHeader(
    state: NavigationSearchState,
    connections: List<HostSession>,
    split: Boolean,
    filter: NavigationFilter,
    total: Int,
    tabletCounts: Map<NavigationFilter, Int>?,
    compactCreate: (() -> Unit)?,
    changeFilter: (NavigationFilter) -> Unit,
    phoneHeader: @Composable () -> Unit,
) {
    val motion = LocalMotion.current && !split
    val searching = state.searching
    val query = state.query
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val shortcuts = navigationShortcuts(connections, filter)
    AnimatedContent(
        targetState = searching || split,
        transitionSpec = {
            if (!motion) (EnterTransition.None togetherWith ExitTransition.None) using null
            else {
                val pivot = TransformOrigin(.85f, .5f)
                (fadeIn(tween(170)) + scaleIn(tween(190), .94f, pivot)) togetherWith
                    (fadeOut(tween(105)) + scaleOut(tween(120), .94f, pivot)) using
                    SizeTransform(clip = false) { _, _ -> tween(190) }
            }
        },
        label = "Navigation search",
    ) { showSearch ->
        if (showSearch) Column {
            AnimatedVisibility(
                visible = !split || searching,
                enter = if (LocalMotion.current) expandVertically(tween(170)) + fadeIn(tween(130))
                    else EnterTransition.None,
                exit = if (LocalMotion.current) shrinkVertically(tween(140)) + fadeOut(tween(100))
                    else ExitTransition.None,
            ) {
                Column(Modifier.focusRequester(searchFocus)) {
                    SearchField(
                        query, if (split) ui("搜索会话或项目") else ui("搜索会话、项目、标签或模型"),
                        Modifier.keepPanelStill(),
                        autoFocus = !LocalActivityPaused.current, onCancel = {
                            state.hide()
                            focus.clearFocus()
                        },
                        change = state::change,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (split && searching) LaunchedEffect(state.focusRequest) {
                    if (searchFocus.requestFocus()) keyboard?.show()
                }
            }
            // Keep the search field mounted during IME transitions so it retains focus.
            val counts = tabletCounts ?: remember(connections, query) {
                derivedStateOf { navigationCounts(connections, query).toMap() }
            }.value
            SessionFilters(shortcuts, counts, filter, compactCreate, changeFilter)
        } else phoneHeader()
    }
    if (filter != NavigationFilter.All &&
        (!split && !searching || filter !in shortcuts))
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Hint(filter.label + " " + total, Modifier.weight(1f))
            Action(I.Close, ui("取消筛选")) { changeFilter(NavigationFilter.All) }
        }
}
