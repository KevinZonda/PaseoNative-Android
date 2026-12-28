package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.ExplorerPosition
import com.kevinzonda.paseo.feature.files.ExplorerSort
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill

@Composable
internal fun TabletFileToolbar(
    cwd: String,
    state: ExplorerPosition,
    compact: Boolean,
    writable: Boolean,
    canCreate: Boolean,
    offline: Boolean,
    query: String,
    searching: Boolean,
    showSearch: (Boolean) -> Unit,
    change: (String) -> Unit,
    create: (String) -> Unit,
    refresh: () -> Unit,
) {
    // The input stays mounted when the keyboard reduces the available height.
    if (searching) {
        val requester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).focusRequester(requester)) {
            SearchField(
                query, ui("搜索工作区文件"), Modifier.fillMaxWidth().keepPanelStill(),
                autoFocus = true,
                onCancel = {
                    focus.clearFocus()
                    showSearch(false)
                },
                clearDescription = ui("清空文件搜索"),
                change = change,
            )
        }
        LaunchedEffect(requester) {
            if (requester.requestFocus()) keyboard?.show()
        }
        if (compact) return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep enough of the selected folder visible beside its reset button at 280 dp.
        val overflowRefresh = maxWidth < 320.dp && writable && !offline
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExplorerLocation(query, cwd, state, Modifier.weight(1f))
            if (!searching) Action(I.Search, ui("搜索工作区文件"), tint = muted) { showSearch(true) }
            if (writable && !offline) FileMenuButton(
                I.Add, ui("新建文件或文件夹"),
                enabled = canCreate,
                items = listOf(
                    CouiMenuItem("file", ui("新建文件"), I.NoteAdd),
                    CouiMenuItem("directory", ui("新建文件夹"), I.CreateNewFolder),
                ),
                select = create,
            )
            if (!overflowRefresh) Action(I.Refresh, if (offline) ui("重新连接") else ui("刷新文件"),
                tint = muted, click = refresh)
            FileViewMenu(state, if (overflowRefresh) refresh else null)
        }
    }
}

@Composable
private fun FileViewMenu(state: ExplorerPosition, refresh: (() -> Unit)?) {
    FileMenuButton(
        I.MoreHoriz, ui("排序与显示"),
        checked = true,
        highlighted = state.hidden,
        items = buildList<CouiMenuItem<String>> {
            for (order in ExplorerSort.entries) {
                add(CouiMenuItem(order.name, order.label, selected = state.sort == order))
            }
            add(CouiMenuItem("direction", if (state.descending) ui("升序") else ui("降序"),
                if (state.descending) I.ArrowUpward else I.ArrowDownward, dividerBefore = true))
            add(CouiMenuItem("hidden", if (state.hidden) ui("隐藏点文件") else ui("显示隐藏文件"),
                if (state.hidden) I.Visibility else I.VisibilityOff))
            add(CouiMenuItem("collapse", ui("折叠所有目录"), I.UnfoldLess))
            if (refresh != null) add(CouiMenuItem("refresh", ui("刷新文件"), I.Refresh))
        },
    ) { value ->
        when (value) {
            "refresh" -> refresh?.invoke()
            "hidden" -> state.hidden = !state.hidden
            "direction" -> state.descending = !state.descending
            "collapse" -> {
                state.expanded = emptySet()
                state.selected = "."
            }
            else -> {
                val order = ExplorerSort.valueOf(value)
                state.descending = if (state.sort == order) !state.descending else order != ExplorerSort.Name
                state.sort = order
            }
        }
    }
}

@Composable
private fun FileMenuButton(
    icon: ImageVector,
    label: String,
    items: List<CouiMenuItem<String>>,
    enabled: Boolean = true,
    checked: Boolean = false,
    highlighted: Boolean = false,
    select: (String) -> Unit,
) {
    val anchor = rememberCouiMenuAnchor()
    var open by remember { mutableStateOf(false) }
    Box {
        Action(icon, label, Modifier.couiMenuAnchor(anchor), if (highlighted) accent else muted, enabled) {
            anchor.open { open = true }
        }
        Menu(
            expanded = open,
            anchor = anchor,
            onDismissRequest = { open = false },
            items = items,
            showSelectionCheckmark = checked,
            onItemClick = {
                open = false
                select(it.value)
            },
        )
    }
}
