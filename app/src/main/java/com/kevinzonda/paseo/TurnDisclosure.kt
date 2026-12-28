package com.kevinzonda.paseo

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class TurnExpansion(initial: Set<String> = emptySet()) {
    var keys by mutableStateOf(initial)
        private set

    fun reveal(row: StreamRow, target: String): Boolean {
        val summary = row.turnSummary ?: return false
        if (summary.expanded || target == row.id) return false
        keys = keys + summary.key
        return true
    }

    fun toggle(row: StreamRow) {
        val summary = row.turnSummary ?: return
        keys = if (summary.expanded) keys - summary.key else keys + summary.key
    }
}

@Composable
internal fun rememberTurnExpansion(owner: String, initial: Set<String> = emptySet()) = rememberSaveable(
    owner,
    saver = listSaver<TurnExpansion, String>(
        save = { it.keys.toList() },
        restore = { TurnExpansion(it.toSet()) },
    ),
) { TurnExpansion(initial) }

private data class TurnAnchor(val id: String, val offset: Int)

// Expanding a turn inserts lazy items below the summary. In reverse layout its
// index changes. Request the new index only once Compose has applied the rows,
// or an intervening measure can clamp it to the last item of the OLD list.
@Composable
internal fun rememberTurnToggle(
    list: LazyListState,
    turns: TurnExpansion,
    rows: List<StreamRow>,
    leadingItems: Int = 0,
    onPlaced: () -> Unit,
): (StreamRow) -> Unit {
    val scope = rememberCoroutineScope()
    val placed by rememberUpdatedState(onPlaced)
    var pending by remember(list, turns) { mutableStateOf<TurnAnchor?>(null) }
    pending?.let { anchor ->
        val index = rows.indexOfFirst { it.id == anchor.id }
        SideEffect {
            pending = null
            if (index < 0) return@SideEffect
            val layout = list.layoutInfo
            list.requestScrollToItem(index + leadingItems, -anchor.offset)
            scope.launch {
                snapshotFlow { list.layoutInfo }.first { it !== layout }
                if (!list.isScrollInProgress) placed()
            }
        }
    }
    return remember(list, turns) {
        toggle@{ row ->
            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.id } ?: return@toggle
            pending = TurnAnchor(row.id, item.offset)
            turns.toggle(row)
        }
    }
}

@Composable
internal fun ToolTranscriptBox(
    modifier: Modifier,
    rows: List<StreamRow>,
    connected: Boolean,
    inspector: ToolInspector,
    onSubagent: (Entry) -> Unit,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    ToolInspectorHost(rows, connected, onSubagent, inspector) {
        TranscriptBox(modifier, contentAlignment, content)
    }
}
