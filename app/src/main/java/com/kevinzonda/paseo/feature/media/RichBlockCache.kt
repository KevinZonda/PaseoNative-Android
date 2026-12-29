package com.kevinzonda.paseo.feature.media

import androidx.compose.ui.text.AnnotatedString

internal const val TABLE_PREVIEW = 7

// Sampling already splits the preview rows. Reuse those cells on first display and
// on scroll re-entry, leaving the rest of a large table lazy.
internal class DisplayTable private constructor(
    val table: BlockTable?,
    val columnUnits: IntArray,
    private val preview: List<List<String>> = emptyList(),
    val previewBytes: Long = 0L,
) {
    fun row(index: Int): List<String> = preview.getOrNull(index) ?: requireNotNull(table).row(index)

    companion object {
        fun parse(source: String): DisplayTable {
            val table = BlockTable.parse(source, forDisplay = true)
                ?: return DisplayTable(null, IntArray(0))
            val units = IntArray(table.columns.size)
            val preview = ArrayList<List<String>>(TABLE_PREVIEW)
            var bytes = 0L
            repeat(minOf(20, table.rowCount)) { index ->
                val row = table.row(index)
                if (index < TABLE_PREVIEW && index == preview.size) {
                    val weight = 64L + 64L * row.size + row.sumOf { 2L * it.length }
                    if (bytes + weight <= 64 * 1024) {
                        preview.add(row)
                        bytes += weight
                    }
                }
                for (col in units.indices) {
                    units[col] = maxOf(units[col], blockUnits(row[col].take(72)))
                }
            }
            return DisplayTable(table, units, preview, bytes)
        }
    }
}

internal data class HighlightKey(val code: String, val language: String, val dark: Boolean)

// UI-thread only. A transcript owns these caches. Never retain a composable,
// its selection state, or link callbacks.
internal class RichBlockCache {
    private val tables = WeightedLru<String, DisplayTable>(32, 1024L * 1024)
    private val highlights = WeightedLru<HighlightKey, AnnotatedString>(48, 1024L * 1024)
    private val cells = WeightedLru<Pair<String, String>, MdPiece.Line>(192, 256L * 1024)

    // Keep the inline parse and resolved destinations independent of font, theme
    // and the current click handler. A workspace change must resolve links again.
    fun cell(text: String, cwd: String): MdPiece.Line? {
        val key = text to cwd
        cells[key]?.let { return it }
        val line = markdownCellLine(text, cwd) ?: return null
        val bytes = 192L + 2L * (text.length + cwd.length) + line.parts.sumOf { (run, target) ->
            256L + 2L * run.text.length + 2L * (run.url?.length ?: 0) + 2L * (target?.path?.length ?: 0)
        }
        cells.put(key, line, bytes)
        return line
    }

    fun table(source: String): DisplayTable? =
        if (source.length <= 256 * 1024) tables[source] else null

    fun storeTable(source: String, display: DisplayTable) {
        // The trimmed source may be a separate copy. BlockLines uses two IntArrays.
        val rows = display.table?.rowCount ?: 0
        tables.put(source, display, 512L + 4L * source.length + 8L * rows +
            32L * display.columnUnits.size + display.previewBytes)
    }

    fun highlight(key: HighlightKey): AnnotatedString? = highlights[key]

    fun storeHighlight(key: HighlightKey, text: AnnotatedString) {
        val estimate = 256L + 4L * key.code.length + 2L * key.language.length + 256L * text.spanStyles.size
        highlights.put(key, text, estimate)
    }
}
