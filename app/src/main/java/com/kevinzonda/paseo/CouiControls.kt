package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.chip.ChipTabRow
import com.itos.coui.chip.CouiChipTabItem
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.itos.coui.search.SearchBar
import com.itos.coui.search.rememberCouiSearchBarState

internal val LocalGlassLevel = compositionLocalOf { 0 }

// These kit components have built-in glass and springs that cannot be disabled individually.
@Composable
internal fun useFloatingControls() =
    LocalGlassLevel.current > 0 && LocalMotion.current &&
        !LocalInspectionMode.current && LocalView.current.isHardwareAccelerated

// Collect only the backing surface. Sampling an ancestor that includes the control itself
// would feed a glass layer back into its own renderer when hosted inside a drawer.
@Composable
internal fun ControlSurface(modifier: Modifier, content: @Composable (CouiBackdrop) -> Unit) {
    val source = rememberCouiBackdrop()
    Box(modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().couiBackdrop(source).background(palette.background))
        content(source)
    }
}

@Composable
internal fun SearchField(
    query: String,
    hint: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    onCancel: (() -> Unit)? = null,
    clearDescription: String = ui("清空搜索"),
    onClearClick: (() -> Unit)? = null,
    change: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(autoFocus || query.isNotEmpty()) }
    val cancel: () -> Unit = {
        expanded = false
        change("")
        onCancel?.invoke()
    }
    if (useFloatingControls()) {
        ControlSurface(modifier) { source ->
            SearchBar(
                state = rememberCouiSearchBarState(expanded),
                query = query,
                // COUI sends the same edit for clear and backspace. Only cancel ends editing.
                onQueryChange = change,
                onExpandedChange = { if (it) expanded = true else cancel() },
                placeholder = hint,
                cancelText = ui("取消"),
                clearDescription = clearDescription,
                backdrop = source,
            )
        }
    } else {
        val focus = remember { FocusRequester() }
        LaunchedEffect(focus) { if (autoFocus) focus.requestFocus() }
        Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(query, hint, Modifier.weight(1f).focusRequester(focus), update = change)
            if (query.isNotEmpty()) Action(I.Close, clearDescription) {
                change("")
                onClearClick?.invoke()
            }
            if (onCancel != null) LinkButton(cancel) { Text(ui("取消")) }
        }
    }
}

@Composable
internal fun FilterTabs(labels: List<String>, selected: Int, modifier: Modifier = Modifier, select: (Int) -> Unit) {
    if (useFloatingControls()) {
        ControlSurface(modifier) { source ->
            ChipTabRow(
                items = labels.mapIndexed { index, label -> CouiChipTabItem(index, label) },
                selectedKey = selected,
                onSelectedKeyChange = { select(it as Int) },
                backdrop = source,
                selectedColor = palette.primaryContainer,
                selectedContentColor = accent,
            )
        }
    } else {
        Box(modifier) { SelectRow("", labels, selected, change = select) }
    }
}

@Composable
internal fun ExplorerSortMenu(state: ExplorerPosition, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val anchor = rememberCouiMenuAnchor()
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().couiMenuAnchor(anchor).tactile { anchor.open { expanded = true } }
                .heightIn(min = 44.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(state.sort.label, color = muted, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Icon(if (state.descending) I.ArrowDownward else I.ArrowUpward, ui("排序"), Modifier.size(16.dp), muted)
        }
        val options = ExplorerSort.entries.map { order ->
            CouiMenuItem(order.name, order.label, selected = state.sort == order)
        } + listOf(
            CouiMenuItem("direction", if (state.descending) ui("升序") else ui("降序"),
                if (state.descending) I.ArrowUpward else I.ArrowDownward, dividerBefore = true),
            CouiMenuItem("collapse", ui("折叠所有目录"), I.UnfoldLess),
        )
        Menu(
            expanded = expanded,
            anchor = anchor,
            onDismissRequest = { expanded = false },
            items = options,
            showSelectionCheckmark = true,
            onItemClick = { item ->
                expanded = false
                when (item.value) {
                    "direction" -> state.descending = !state.descending
                    "collapse" -> {
                        state.expanded = emptySet()
                        state.selected = "."
                    }
                    else -> {
                        val order = ExplorerSort.valueOf(item.value)
                        state.descending = if (state.sort == order) !state.descending else order != ExplorerSort.Name
                        state.sort = order
                    }
                }
            },
        )
    }
}
