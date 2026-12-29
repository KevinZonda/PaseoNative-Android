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
    private val pages = WeightedLru<String, MdPage>(48, 4L * 1024 * 1024)
    private val heights = WeightedLru<MarkdownHeightKey, Int>(96, 1024L * 1024)
    private val blockMeasurements = WeightedLru<MarkdownHeightKey, IntArray>(48, 1024L * 1024)

    operator fun get(text: String): MdPage? = if (text.length <= MaxChars) pages[text] else null

    fun store(text: String, page: MdPage) {
        if (text.length > MaxChars) return
        pages.put(text, page, 128L + 2L * text.length + page.blocks.sumOf { it.estimatedBytes() })
    }

    fun height(key: MarkdownHeightKey): Int? =
        if (key.text.length <= MaxChars) heights[key] else null

    fun storeHeight(key: MarkdownHeightKey, height: Int) {
        if (height > 0) heights.put(key, height, 128L + 2L * key.text.length)
    }

    // The renderer progressively fills in measured blocks on the main thread.
    fun blockHeights(key: MarkdownHeightKey): IntArray? =
        if (key.text.length <= MaxChars) blockMeasurements[key] else null

    fun storeBlockHeights(key: MarkdownHeightKey, heights: IntArray) {
        blockMeasurements.put(key, heights, 128L + 2L * key.text.length + 4L * heights.size)
    }

    private companion object {
        const val MaxChars = 512 * 1024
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

private class WeightedLru<K, V>(private val limit: Int, private val budget: Long) {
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
