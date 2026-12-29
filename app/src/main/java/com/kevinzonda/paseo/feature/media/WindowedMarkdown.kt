package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.feature.chat.LocalStreamReading
import com.kevinzonda.paseo.navigation.LocalChatWidth
import kotlin.math.roundToInt

// One reverse-list item keeps the reply's identity, selection, gallery, footer and
// saved position together. Only the blocks around the viewport need Compose nodes.
internal data class MarkdownViewport(val bottom: Int?, val height: Int) {
    // A prefetched reply entering from the composer needs its first paragraphs.
    // Keep that window anchored to the top even if measuring changes the total.
    fun edge(total: Int): Int =
        if (bottom == null) minOf(total, height) else (total - bottom).coerceAtLeast(0)
}

private fun viewportStep(height: Int) = (height / 5).coerceAtLeast(1)

internal fun markdownViewport(bottom: Int?, height: Int, towardLatest: Boolean): MarkdownViewport {
    if (bottom == null) return MarkdownViewport(if (towardLatest) null else 0, height)
    // Quantize around the nearest step. With half a screen of overscan, at least
    // 40% of a screen remains on either side for the next placement-only scroll.
    val step = viewportStep(height)
    return MarkdownViewport((bottom.coerceAtLeast(0) + step / 2) / step * step, height)
}

private fun LazyListState.viewport(id: String, fallback: Int): MarkdownViewport {
    val info = layoutInfo
    val height = info.viewportSize.height.takeIf { it > 0 } ?: fallback.coerceAtLeast(1)
    val row = info.visibleItemsInfo.firstOrNull { it.key == id }
    // LazyColumn can premeasure the next row before it appears in layoutInfo.
    // In reverseLayout a backward scroll reveals the top of that reply first.
    return markdownViewport(row?.let { info.viewportStartOffset - it.offset }, height,
        towardLatest = row == null && lastScrolledBackward)
}

private fun MdBlock.estimatedLines(columns: Int): Int = when (this) {
    is MdBlock.Body -> {
        var units = 0
        var lines = 1
        for (run in runs) for (ch in run.text) {
            if (ch == '\n') {
                lines++
                units = 0
            } else {
                units += if (ch.code < 128) 1 else 2
                if (units > columns) {
                    lines++
                    units = 1
                }
            }
        }
        lines
    }
    is MdBlock.Fence -> 3 + code.count { it == '\n' }
    is MdBlock.Table -> 2 * source.count { it == '\n' }.coerceAtLeast(1)
    is MdBlock.Group -> children.sumOf { it.estimatedLines(columns) }.coerceAtLeast(1)
    MdBlock.Rule -> 1
}

internal class BlockLayout(
    key: MarkdownHeightKey,
    chunks: MarkdownBodyChunks,
    private val gap: Int,
    private val line: Float,
    private val columns: Int,
    cache: TranscriptMarkdownCache?,
) {
    var key = key
        private set
    private var chunks = chunks

    private fun estimate(index: Int) = (this.chunks.blocks[index].estimatedLines(columns) * line).roundToInt()

    // A duplicate reply can be mounted at the same time. Each layout must own
    // the heights used to compute its own offsets.
    private var heights = (cache?.blockHeights(key)?.takeIf { it.size == chunks.blocks.size }?.copyOf()
        ?: IntArray(chunks.blocks.size, ::estimate)).also { cache?.storeBlockHeights(key, it) }
    var offsets = IntArray(heights.size + 1)
        private set
    var mounted = IntRange.EMPTY
    val slots = mutableMapOf<Int, @Composable () -> Unit>()
    var registered: IntArray? = null

    init { update(0) }

    // Return the first changed offset. The common streaming case reuses both
    // arrays and the measured prefix, including offscreen tables and images.
    fun refresh(next: MarkdownBodyChunks, nextKey: MarkdownHeightKey, cache: TranscriptMarkdownCache?): Int {
        if (next === chunks && nextKey == key) return Int.MAX_VALUE
        val same = next.sharedPrefix(chunks)
        val size = next.blocks.size
        // Published height arrays belong to the settled reply's cache entry.
        if (size != heights.size || key.text.isNotEmpty()) heights = heights.copyOf(size)
        if (size + 1 != offsets.size) offsets = offsets.copyOf(size + 1)
        chunks = next
        key = nextKey
        for (i in same until size) heights[i] = estimate(i)
        // Adding or removing a block can change the gap after the last shared row.
        update((same - 1).coerceAtLeast(0))
        if (mounted.last >= size) mounted = mounted.first until size
        cache?.storeBlockHeights(key, heights)
        return same
    }

    fun update(from: Int) {
        for (i in from until heights.size) {
            val spacing = if (i == heights.lastIndex || chunks.isContinuation(i + 1)) 0 else gap
            offsets[i + 1] = offsets[i] + heights[i] + spacing
        }
    }

    fun measure(index: Int, height: Int): Boolean {
        if (heights[index] == height) return false
        heights[index] = height
        return true
    }

    fun blockAt(y: Int): Int {
        val index = offsets.binarySearch(y)
        return (if (index >= 0) index else -index - 2).coerceIn(0, heights.lastIndex)
    }

    // When the finger rocks across a window boundary, avoid disposing and
    // subcomposing the same paragraph each time. Only reuse an existing slot,
    // and only if it fits inside one extra step. Never warm a new block here.
    fun firstBlock(top: Int, step: Int): Int {
        val first = blockAt(top)
        return if (first - 1 in mounted && offsets[first - 1] >= top - step) first - 1 else first
    }

    fun lastBlock(bottom: Int, step: Int): Int {
        val last = blockAt(bottom)
        return if (last + 1 in mounted && offsets[last + 2] <= bottom + step) last + 1 else last
    }
}

@Composable
internal fun WindowedMarkdown(
    modifier: Modifier,
    list: LazyListState,
    id: String,
    text: String,
    font: Float,
    chunks: MarkdownBodyChunks,
    starts: IntArray?,
    selection: SelectionState,
    streaming: Boolean = false,
    block: @Composable (Int) -> Unit,
) {
    val cache = LocalTranscriptMarkdown.current
    val widthLimit = LocalChatWidth.current
    val fallback = LocalWindowInfo.current.containerSize.height
    val viewport by remember(list, id, fallback) {
        derivedStateOf(structuralEqualityPolicy()) { list.viewport(id, fallback) }
    }
    val selecting by remember(selection) { derivedStateOf { selection.selectedTexts.isNotEmpty() } }
    val reading = LocalStreamReading.current
    val placed = remember { mutableStateOf<MarkdownViewport?>(null) }
    if (reading != null) DisposableEffect(reading, id, list, fallback) {
        reading.windows[id] = { placed.value == viewport }
        onDispose { reading.windows.remove(id) }
    }
    val holder = remember(cache, widthLimit, font) { object { var layout: BlockLayout? = null } }
    val render by rememberUpdatedState(block)
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val prose = if (widthLimit == Dp.Infinity) width else minOf(width, widthLimit.roundToPx())
        val key = MarkdownHeightKey(if (streaming) "" else text, width, density, fontScale, font, prose)
        val saved = if (streaming) null else cache
        val page = holder.layout?.takeIf {
            it.key.width == width && it.key.density == density && it.key.fontScale == fontScale
        } ?: BlockLayout(
            key, chunks, 10.dp.roundToPx(), (font * 1.54f).sp.toPx(),
            (prose * 2 / font.sp.toPx()).toInt().coerceAtLeast(1), saved,
        ).also { holder.layout = it }
        val changedFrom = page.refresh(chunks, key, saved)
        val view = viewport
        val total = page.offsets.last()
        val overscan = view.height / 2
        val bottom = view.edge(total)
        val retain = if (changedFrom == Int.MAX_VALUE) viewportStep(view.height) else 0
        var last = page.lastBlock(bottom + overscan, retain)
        var first = page.firstBlock(bottom - view.height - overscan, retain)
        // Keep both handles and everything between them mounted while extending
        // a selection. Reclaim the extra nodes as soon as the selection clears.
        if (selecting && !page.mounted.isEmpty()) {
            first = minOf(first, page.mounted.first)
            last = maxOf(last, page.mounted.last)
        }
        val measured = ArrayDeque<Placeable>(last - first + 1)
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        var changed = Int.MAX_VALUE
        var updateFrom = if (starts !== page.registered) 0 else changedFrom
        fun measure(i: Int): Placeable {
            // Keep the same subcomposition for overlapping blocks as the window
            // moves. In particular a table shouldn't recompose on every step.
            val slot = page.slots.getOrPut(i) { { render(i) } }
            val placeable = subcompose(i, slot).single().measure(childConstraints)
            if (page.measure(i, placeable.height)) changed = minOf(changed, i)
            return placeable
        }
        for (i in first..last) measured.addLast(measure(i))
        // Lines can be shorter than estimated, especially on wide screens. Fill
        // any newly exposed space now, even if the gesture stops on this frame.
        while (changed != Int.MAX_VALUE) {
            updateFrom = minOf(updateFrom, changed + 1)
            page.update(changed)
            changed = Int.MAX_VALUE
            val edge = view.edge(page.offsets.last())
            val start = page.blockAt(edge - view.height - overscan)
            val end = page.blockAt(edge + overscan)
            while (first > start) measured.addFirst(measure(--first))
            while (last < end) measured.addLast(measure(++last))
        }
        page.mounted = first..last
        page.slots.keys.removeAll { it !in page.mounted }
        if (starts != null && updateFrom != Int.MAX_VALUE) {
            page.registered = starts
            for (i in updateFrom until chunks.blocks.size) {
                if (!chunks.isContinuation(i)) starts[chunks.sourceIndex(i)] = page.offsets[i]
            }
        }
        layout(width, page.offsets.last()) {
            measured.forEachIndexed { i, child -> child.placeRelative(0, page.offsets[first + i]) }
            placed.value = view
        }
    }
}
