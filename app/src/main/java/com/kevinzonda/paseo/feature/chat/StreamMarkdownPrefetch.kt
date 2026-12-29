package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.RichMarkdownParser
import com.kevinzonda.paseo.feature.media.isPlainMarkdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private data class MarkdownWindow(val first: Int, val last: Int, val rows: List<StreamRow>)

@Composable
internal fun PrefetchTranscriptMarkdown(
    list: LazyListState,
    rows: List<StreamRow>,
    leadingItems: Int,
    running: Boolean,
) {
    val cache = LocalTranscriptMarkdown.current ?: return
    val latestRows by rememberUpdatedState(rows)
    LaunchedEffect(list, cache, leadingItems, running) {
        // Compare indices before doing any lookups. Pixel changes within a long reply
        // don't invalidate composition or restart a parser.
        snapshotFlow {
            val items = list.layoutInfo.visibleItemsInfo
            if (items.isEmpty()) null else MarkdownWindow(
                items.first().index - leadingItems, items.last().index - leadingItems, latestRows,
            )
        }.map { window ->
            if (window == null) emptyList()
            else adjacentMarkdown(window.rows, window.first, window.last, running)
        }.distinctUntilChanged().collectLatest { texts ->
            for (text in texts) {
                if (cache[text] != null) continue
                val page = withContext(Dispatchers.Default) {
                    RichMarkdownParser { ensureActive() }.update(text, streaming = false)
                }
                cache.store(text, page)
            }
        }
    }
}

// Both lists are newest first. Look past prompts and tools but bound speculative work
// to one reply on each side, prioritizing the older history when scrolling from the tail.
internal fun adjacentMarkdown(rows: List<StreamRow>, first: Int, last: Int, running: Boolean): List<String> {
    fun candidate(edge: Int, step: Int): String? {
        for (distance in 1..6) {
            val row = rows.getOrNull(edge + distance * step) ?: return null
            if (row.type != "assistant_message") continue
            if (running && row.footer?.latest == true && row.footer.status.isBlank()) continue
            val text = row.entries.first().text
            if (text.length !in 1..131_072 || text.length <= 256 && text.isPlainMarkdown(0)) continue
            return text
        }
        return null
    }
    return listOfNotNull(candidate(last, 1), candidate(first, -1))
}
