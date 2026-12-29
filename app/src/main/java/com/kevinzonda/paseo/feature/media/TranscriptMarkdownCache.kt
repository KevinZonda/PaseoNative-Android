package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalTranscriptMarkdown = staticCompositionLocalOf<TranscriptMarkdownCache?> { null }

internal data class MarkdownHeightKey(
    val text: String,
    val width: Int,
    val density: Float,
    val fontScale: Float,
    val fontSize: Float,
    val proseWidth: Int = width,
)

// One cache per mounted transcript, accessed on the UI thread. Only settled projections
// are retained. Heights can outlive a page so a cache miss still has a useful placeholder.
internal class TranscriptMarkdownCache {
    val richBlocks = RichBlockCache()
    private val pages = WeightedLru<String, MdPage>(48, 4L * 1024 * 1024)
    // A settled, single-part reply can reuse its source verbatim. Keep only the
    // decision (including media-only misses), never a second clipboard payload.
    private val copyable = WeightedLru<String, Boolean>(64, 512L * 1024)

    fun canCopy(text: String): Boolean? = if (text.length <= 65536) copyable[text] else null

    fun storeCopyable(text: String, value: Boolean) {
        if (text.length <= 65536) copyable.put(text, value, 128L + 2L * text.length)
    }

    private val heights = MeasuredLayouts<Int>(96)
    private val blockMeasurements = MeasuredLayouts<IntArray>(48)
    private var lastImmediateFrame = Long.MIN_VALUE

    // A fling can expose several uncached rows in a single measure pass. Allow
    // only one synchronous GFM fallback across the whole transcript per frame.
    fun claimImmediateParse(frameMillis: Long): Boolean {
        if (frameMillis == lastImmediateFrame) return false
        lastImmediateFrame = frameMillis
        return true
    }

    operator fun get(text: String): MdPage? = if (text.length <= MaxChars) pages[text] else null

    fun store(text: String, page: MdPage) {
        if (text.length > MaxChars) return
        pages.put(text, page, 128L + 2L * text.length + page.blocks.sumOf { it.estimatedBytes() })
    }

    fun height(key: MarkdownHeightKey): Int? =
        if (key.text.length <= MaxChars) heights[key] else null

    fun storeHeight(key: MarkdownHeightKey, height: Int) {
        if (height > 0) heights.put(key, height, 128L)
    }

    // The renderer progressively fills in measured blocks on the main thread.
    fun blockHeights(key: MarkdownHeightKey): IntArray? =
        if (key.text.length <= MaxChars) blockMeasurements[key] else null

    fun storeBlockHeights(key: MarkdownHeightKey, heights: IntArray) {
        blockMeasurements.put(key, heights, 128L + 4L * heights.size)
    }

    private companion object {
        const val MaxChars = 512 * 1024
    }
}

// Keep an exact width for wrapping, but don't let a single reply evict the
// transcript as split-screen or freeform windows resize through many widths.
// Charge the text once and keep the three most recently used pane layouts.
private class MeasuredLayouts<V>(limit: Int) {
    private class Layout<V>(val metrics: MarkdownHeightKey, val value: V, val bytes: Long)
    private val budget = 1024L * 1024
    private val entries = WeightedLru<String, ArrayList<Layout<V>>>(limit, budget)

    operator fun get(key: MarkdownHeightKey): V? {
        val layouts = entries[key.text] ?: return null
        val metrics = key.copy(text = "")
        val index = layouts.indexOfFirst { it.metrics == metrics }
        if (index < 0) return null
        if (index != layouts.lastIndex) layouts.add(layouts.removeAt(index))
        return layouts.last().value
    }

    fun put(key: MarkdownHeightKey, value: V, bytes: Long) {
        val textBytes = 2L * key.text.length
        if (textBytes + bytes > budget) return
        val layouts = entries[key.text] ?: ArrayList(3)
        val metrics = key.copy(text = "")
        layouts.removeAll { it.metrics == metrics }
        var total = textBytes + bytes + layouts.sumOf { it.bytes }
        while (layouts.size >= 3 || total > budget) total -= layouts.removeAt(0).bytes
        layouts.add(Layout(metrics, value, bytes))
        entries.put(key.text, layouts, total)
    }
}

// Account for the source key separately. A short character budget alone can hide thousands
// of styled runs or repeated reference destinations. Parser nesting is capped at 18.
private fun MdBlock.estimatedBytes(): Long = 96L + when (this) {
    is MdBlock.Body -> runs.sumOf { 112L + 2L * it.text.length + 2L * (it.url?.length ?: 0) }
    is MdBlock.Group -> children.sumOf { it.estimatedBytes() } +
        2L * (marker?.length ?: 0) + 2L * (quoteBody?.length ?: 0)
    is MdBlock.Fence -> 2L * (code.length + language.length)
    is MdBlock.Table -> 2L * source.length
    MdBlock.Rule -> 0L
}

internal class WeightedLru<K, V>(private val limit: Int, private val budget: Long) {
    private class Value<V>(val data: V, val bytes: Long)
    private val items = LinkedHashMap<K, Value<V>>(limit, .75f, true)
    private var bytes = 0L

    operator fun get(key: K): V? = items[key]?.data

    fun put(key: K, value: V, weight: Long) {
        if (weight > budget) return
        bytes += weight - (items.put(key, Value(value, weight))?.bytes ?: 0L)
        if (items.size <= limit && bytes <= budget) return
        val oldest = items.values.iterator()
        while (items.size > limit || bytes > budget) {
            bytes -= oldest.next().bytes
            oldest.remove()
        }
    }
}
