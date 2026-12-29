package com.kevinzonda.paseo.feature.media

import androidx.compose.ui.text.AnnotatedString

// Column samples depend only on the source, not on the pane width, text scale or
// current page. Keep the maxima, not a second copy of the cells.
internal class DisplayTable private constructor(val table: BlockTable?, val columnUnits: IntArray) {
    companion object {
        fun parse(source: String): DisplayTable {
            val table = BlockTable.parse(source, forDisplay = true)
                ?: return DisplayTable(null, IntArray(0))
            val units = IntArray(table.columns.size)
            repeat(minOf(20, table.rowCount)) { index ->
                val row = table.row(index)
                for (col in units.indices) {
                    units[col] = maxOf(units[col], blockUnits(row[col].take(72)))
                }
            }
            return DisplayTable(table, units)
        }
    }
}

internal data class HighlightKey(val code: String, val language: String, val dark: Boolean)

// UI-thread only. A transcript owns both caches, and only finished worker results
// enter them. Never retain a composable, its selection state, or link callbacks.
internal class RichBlockCache {
    private val tables = WeightedLru<String, DisplayTable>(32, 1024L * 1024)
    private val highlights = WeightedLru<HighlightKey, AnnotatedString>(48, 1024L * 1024)

    fun table(source: String): DisplayTable? =
        if (source.length <= 256 * 1024) tables[source] else null

    fun storeTable(source: String, display: DisplayTable) {
        // The trimmed source may be a separate copy. BlockLines uses two IntArrays.
        val rows = display.table?.rowCount ?: 0
        tables.put(source, display, 512L + 4L * source.length + 8L * rows + 32L * display.columnUnits.size)
    }

    fun highlight(key: HighlightKey): AnnotatedString? = highlights[key]

    fun storeHighlight(key: HighlightKey, text: AnnotatedString) {
        val estimate = 256L + 4L * key.code.length + 2L * key.language.length + 256L * text.spanStyles.size
        highlights.put(key, text, estimate)
    }
}
