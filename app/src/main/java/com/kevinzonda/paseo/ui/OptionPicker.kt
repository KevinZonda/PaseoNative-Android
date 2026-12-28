package com.kevinzonda.paseo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal data class PickerOption(val id: String, val label: String, val detail: String = "")

@Composable
internal fun OptionPicker(
    label: String,
    selected: String,
    options: List<PickerOption>,
    inset: Dp = 16.dp,
    showDetail: Boolean = false,
    choose: (String) -> Unit,
) {
    var open by remember(label) { mutableStateOf(false) }
    val anchor = rememberCouiMenuAnchor()
    val current = options.find { it.id == selected }
    val compact = options.size in 1..7 &&
        options.all { it.detail.isBlank() && it.label.length <= 24 && '\n' !in it.label }
    Column(Modifier.fillMaxWidth().couiMenuAnchor(anchor)
            .tactile { if (compact) anchor.open { open = true } else open = true }
            .semantics { role = Role.Button }
            .heightIn(min = 48.dp).padding(horizontal = inset, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), fontSize = 15.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box(Modifier.weight(1.6f), contentAlignment = Alignment.CenterEnd) {
                Text(current?.label ?: selected.ifBlank { ui("请选择") }, color = muted, fontSize = 14.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (compact) I.ExpandMore else I.ChevronRight, null, Modifier.size(17.dp), muted)
        }
        if (showDetail && current != null && current.detail.isNotBlank()) Hint(current.detail)
    }
    if (compact) {
        Menu(
            expanded = open, anchor = anchor, onDismissRequest = { open = false },
            items = options.map { CouiMenuItem(it.id, it.label, selected = it.id == selected) },
            showSelectionCheckmark = true,
            onItemClick = {
                open = false
                choose(it.value)
            },
        )
    } else if (open) {
        PaseoSheet({ open = false }, title = label) {
            var search by remember { mutableStateOf("") }
            if (options.size > 7) SearchField(search, ui("查找{0}", label)) { search = it }
            val matches = options.filter {
                it.label.contains(search, true) || it.detail.contains(search, true) || it.id.contains(search, true)
            }
            if (matches.isEmpty()) {
                Hint(if (options.isEmpty()) ui("当前提供方没有返回可选项") else ui("没有匹配结果"),
                    Modifier.padding(16.dp))
            } else key(search) {
                val list = rememberLazyListState(
                    if (search.isBlank()) matches.indexOfFirst { it.id == selected }.coerceAtLeast(0) else 0
                )
                LazyColumn(Modifier.weight(1f, fill = false).selectableGroup(), state = list) {
                    items(matches) { item ->
                        ChoiceRow(item.label, selected == item.id, item.detail) {
                            open = false
                            choose(item.id)
                        }
                    }
                }
            }
        }
    }
}
