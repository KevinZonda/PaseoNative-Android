package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.RichMarkdownParser
import com.kevinzonda.paseo.feature.media.isImmediateMarkdownLiteral
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withContext

private data class MarkdownWindow(val first: Int, val last: Int, val direction: Int, val rows: List<StreamRow>)

// Positive counts look towards older messages, negative towards newer, zero is idle.
internal class MarkdownLookahead {
    private var direction = 0
    private var edge = 0
    private var changedAt = 0L
    private var depth = 0

    fun update(first: Int, last: Int, step: Int, nowMs: Long): Int {
        val next = if (step > 0) last else first
        if (step != direction || next != edge) {
            val crossed = (next - edge) * step
            depth = when {
                step == 0 -> 0
                step != direction -> 2
                crossed > 1 || (crossed == 1 && nowMs - changedAt <= 120) -> 5
                else -> 2
            }
            direction = step
            edge = next
            changedAt = nowMs
        }
        return if (step < 0) -depth else depth
    }
}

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
        val ahead = MarkdownLookahead()
        val windows = snapshotFlow {
            val items = list.layoutInfo.visibleItemsInfo
            val direction = when {
                !list.isScrollInProgress -> 0
                list.lastScrolledForward -> 1
                list.lastScrolledBackward -> -1
                else -> 0
            }
            if (items.isEmpty()) null else MarkdownWindow(
                items.first().index - leadingItems, items.last().index - leadingItems, direction, latestRows,
            )
        }.map { window ->
            if (window == null) emptyList()
            else {
                val count = ahead.update(window.first, window.last, window.direction, System.nanoTime() / 1_000_000L)
                adjacentMarkdown(window.rows, window.first, window.last, running, count)
            }
        }.distinctUntilChanged().conflate().produceIn(this)
        // Finish one parse even during a fling. Then drop obsolete queued work before
        // starting another reply. Cancelling on each edge change can starve long replies.
        for (texts in windows) {
            var pending = texts.iterator()
            while (pending.hasNext()) {
                val text = pending.next()
                if (cache[text] != null) continue
                val page = withContext(Dispatchers.Default) {
                    RichMarkdownParser { ensureActive() }.update(text, streaming = false)
                }
                if (cache[text] == null) cache.store(text, page)
                windows.tryReceive().getOrNull()?.let { pending = it.iterator() }
            }
        }
    }
}

// At rest, prepare a burst of small replies before the first fling can outrun us.
// During a scroll, keep one reply behind and spend the extra work in front.
internal fun adjacentMarkdown(
    rows: List<StreamRow>, first: Int, last: Int, running: Boolean, ahead: Int = 0,
): List<String> = buildList {
    val resting = ahead == 0
    fun candidates(step: Int, count: Int) {
        val edge = if (step > 0) last else first
        val start = size
        val limit = if (resting) 5 else count
        var budget = 131_072
        for (distance in 1..6 * limit) {
            val row = rows.getOrNull(edge + distance * step) ?: break
            if (row.type != "assistant_message") continue
            if (running && row.footer?.latest == true && row.footer.status.isBlank()) continue
            val text = row.entries.first().text
            if (resting && size > start && text.length > 256) continue
            if (text.length !in 1..budget || text.isImmediateMarkdownLiteral() || text in this) continue
            add(text)
            budget -= text.length
            if (size - start == limit || budget == 0) break
        }
    }
    val step = if (ahead < 0) -1 else 1
    candidates(step, ahead * step)
    candidates(-step, 1)
}
