package com.kevinzonda.paseo.design

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.itos.coui.chip.ChipTabRow
import com.itos.coui.chip.CouiChipTabItem
import com.itos.coui.search.SearchBar
import com.itos.coui.search.rememberCouiSearchBarState
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.ui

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
