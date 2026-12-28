package com.kevinzonda.paseo.feature.files

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui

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
