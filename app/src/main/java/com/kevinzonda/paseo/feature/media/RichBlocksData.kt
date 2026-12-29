package com.kevinzonda.paseo.feature.media

import androidx.compose.ui.text.style.TextAlign
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxTheme
import kotlinx.coroutines.Dispatchers

internal val blockWorkers = Dispatchers.Default.limitedParallelism(2)

internal fun blockLanguage(info: String) =
    info.trimStart().takeWhile { !it.isWhitespace() }.removePrefix("language-").lowercase()

internal fun syntaxForBlock(language: String): SyntaxLanguage? =
    when (val id = blockLanguage(language)) {
        "js",
        "jsx",
        "mjs",
        "cjs" -> SyntaxLanguage.JAVASCRIPT
        "ts",
        "tsx" -> SyntaxLanguage.TYPESCRIPT
        "rs" -> SyntaxLanguage.RUST
        "rb" -> SyntaxLanguage.RUBY
        "kt",
        "kts" -> SyntaxLanguage.KOTLIN
        "py",
        "py3" -> SyntaxLanguage.PYTHON
        "sh",
        "bash",
        "zsh" -> SyntaxLanguage.SHELL
        "cs",
        "c#" -> SyntaxLanguage.CSHARP
        "c++",
        "hpp" -> SyntaxLanguage.CPP
        "golang" -> SyntaxLanguage.GO
        "coffee" -> SyntaxLanguage.COFFEESCRIPT
        "pl" -> SyntaxLanguage.PERL
        else -> SyntaxLanguage.getByName(id)?.takeUnless { it == SyntaxLanguage.DEFAULT }
    }

internal enum class DiffLine {
    Insert,
    Delete,
    Meta,
    Body,
}

internal fun diffLine(line: String) =
    when {
        line.startsWith("+++ ") ||
            line.startsWith("--- ") ||
            line.startsWith("@@") ||
            line.startsWith("diff ") ||
            line.startsWith("index ") -> DiffLine.Meta
        line.startsWith('+') -> DiffLine.Insert
        line.startsWith('-') -> DiffLine.Delete
        else -> DiffLine.Body
    }

// Keep expensive syntax analysis off the UI thread. Avoid pathological inputs with thousands
// of densely nested tokens or a single minified line. Offsets are UTF-16 indices into the original
// source.
internal fun blockHighlights(code: String, language: String, dark: Boolean): List<ColorHighlight> {
    val syntax = syntaxForBlock(language) ?: return emptyList()
    if (code.length !in 1..16384) return emptyList()
    if (code.length > 1024) {
        var length = 0
        for (ch in code) {
            if (ch == '\n' || ch == '\r') length = 0
            else if (++length > 1024) return emptyList()
        }
    }
    val theme =
        if (dark) SyntaxTheme.basic("night", 0xe3e1df, 0x92d6af, 0xc6aeff, 0xffb891, 0xa3a2a6)
        else SyntaxTheme.basic("day", 0x252425, 0x16673f, 0x7940b4, 0xa3401b, 0x65646b)
    return try {
        Highlights.Builder()
            .language(syntax)
            .theme(theme)
            .code(code)
            .build()
            .getHighlights()
            .filterIsInstance<ColorHighlight>()
            .filter {
                it.location.start >= 0 && it.location.end in (it.location.start + 1)..code.length
            }
    } catch (_: RuntimeException) {
        emptyList()
    }
}

// A full document stores offsets only, so very large items copy no strings for offscreen rows.
// Hard-wrap extreme single lines into pieces (without slicing surrogate pairs) for Android Layout.
internal class BlockLines(
    val source: String,
    limit: Int = Int.MAX_VALUE,
    splitLong: Boolean = false,
) {
    private val starts: IntArray
    private val numbers: IntArray
    val count
        get() = starts.size

    val widest: Int
    val previewWidest: Int
    val longest: Int
    private val processed: Int
    val more
        get() = processed < source.length

    init {
        require(limit > 0)
        var offsets = IntArray(minOf(limit, 128))
        var lineNumbers = IntArray(offsets.size)
        var maxUnits = 0
        var previewUnits = 0
        var maxLength = 0
        var n = 0
        var offset = 0
        var line = 1
        do {
            if (n == offsets.size) {
                offsets = offsets.copyOf(minOf(limit, n * 2))
                lineNumbers = lineNumbers.copyOf(offsets.size)
            }
            offsets[n] = offset
            lineNumbers[n++] = line
            val boundary = if (splitLong) minOf(source.length, offset + 1024) else source.length
            var units = 0
            while (offset < boundary && source[offset] != '\n' && source[offset] != '\r') {
                if (splitLong) units += characterUnits(source[offset])
                offset++
            }
            maxUnits = maxOf(maxUnits, units)
            if (n <= CODE_PREVIEW) previewUnits = maxUnits
            maxLength = maxOf(maxLength, offset - offsets[n - 1])
            if (offset == source.length) break
            if (source[offset] == '\n' || source[offset] == '\r') {
                if (source[offset++] == '\r' && source.getOrNull(offset) == '\n') offset++
                line++
            } else if (source[offset].isLowSurrogate() && source[offset - 1].isHighSurrogate())
                offset--
        } while (offset < source.length && n < limit)
        starts = offsets.copyOf(n)
        numbers = lineNumbers.copyOf(n)
        widest = maxUnits
        previewWidest = previewUnits
        longest = maxLength
        processed = offset
    }

    fun lineNumber(index: Int): Int? =
        numbers[index].takeIf { index == 0 || it != numbers[index - 1] }

    fun start(index: Int) = starts[index]

    fun end(index: Int): Int {
        val start = starts[index]
        var end = starts.getOrElse(index + 1) { processed }
        while (end > start && (source[end - 1] == '\r' || source[end - 1] == '\n')) end--
        return end
    }

    fun text(index: Int): String = source.substring(starts[index], end(index))
}

internal enum class BlockCopyFormat {
    Markdown,
    TSV,
    CSV,
}

// GFM splits a row before inline parsing. Escaped pipes are content, even in a code span.
internal fun blockCells(raw: String, limit: Int = Int.MAX_VALUE): List<String> {
    val row = raw.trim()
    val cells = ArrayList<String>()
    val cell = StringBuilder()
    var i = if (row.startsWith('|')) 1 else 0
    var ended = false
    while (i < row.length) {
        val c = row[i++]
        ended = c == '|'
        if (ended) {
            cells.add(cell.toString().trim())
            if (cells.size == limit) return cells
            cell.clear()
        } else if (c == '\\' && i < row.length) {
            if (row[i] != '|') cell.append(c)
            cell.append(row[i++])
        } else cell.append(c)
    }
    if (!ended || cells.isEmpty()) cells.add(cell.toString().trim())
    return cells
}

internal fun blockAlignment(marker: String): TextAlign? {
    val left = marker.startsWith(':')
    val right = marker.endsWith(':')
    val body = marker.removePrefix(":").removeSuffix(":")
    if (body.isEmpty() || !body.all { it == '-' }) return null
    return when {
        left && right -> TextAlign.Center
        right -> TextAlign.Right
        left -> TextAlign.Left
        else -> TextAlign.Start
    }
}

internal class BlockTable
private constructor(
    private val lines: BlockLines,
    val columns: List<TextAlign>,
) {
    val rowCount
        get() = lines.count - 1 // Includes header, skips alignment rule

    fun row(index: Int): List<String> {
        val cells = blockCells(lines.text(if (index == 0) 0 else index + 1), columns.size)
        return List(columns.size) { cells.getOrElse(it) { "" } }
    }

    companion object {
        fun parse(source: String, forDisplay: Boolean = false): BlockTable? {
            val lines = BlockLines(source.trim())
            if (lines.count < 2 || (forDisplay && lines.longest > 16384)) return null
            val header = blockCells(lines.text(0))
            if (forDisplay && header.size > 256) return null
            val alignments = blockCells(lines.text(1)).map { blockAlignment(it) ?: return null }
            if (header.size != alignments.size) return null
            return BlockTable(lines, alignments)
        }
    }
}

internal fun exportBlockTable(source: String, format: BlockCopyFormat): String {
    if (format == BlockCopyFormat.Markdown) return source
    val table = BlockTable.parse(source) ?: return source
    val csv = format == BlockCopyFormat.CSV
    // Ragged Markdown rows may expand greatly when padded. Bound work before allocating.
    require(table.columns.size.toLong() * table.rowCount <= BLOCK_CLIP_LIMIT)
    return (0 until table.rowCount).joinToString(if (csv) "\r\n" else "\n") { row ->
        table.row(row).joinToString(if (csv) "," else "\t") { cell ->
            when {
                !csv -> cell.replace('\t', ' ')
                cell.any { it == '"' || it == ',' || it == '\n' || it == '\r' } ->
                    "\"" + cell.replace("\"", "\"\"") + "\""
                else -> cell
            }
        }
    }
}

internal const val BLOCK_CLIP_LIMIT = 300_000

// Full-width characters (especially CJK) need roughly twice the width of ASCII text.
private fun characterUnits(c: Char) =
    when {
        c == '\t' -> 4
        c.code >= 0x2e80 -> 2
        else -> 1
    }

internal fun blockUnits(text: String): Int = text.sumOf(::characterUnits)
