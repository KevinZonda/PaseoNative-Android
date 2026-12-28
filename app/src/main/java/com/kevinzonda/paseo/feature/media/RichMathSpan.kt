package com.kevinzonda.paseo.feature.media

internal data class RichMathSpan(val tex: String, val endExclusive: Int, val display: Boolean)

// Called at candidate delimiters in Markdown text only, before escaping backslashes.
internal fun richMathSpanAt(text: String, start: Int): RichMathSpan? {
    val first = text.getOrNull(start) ?: return null
    if (first != '$' && first != '\\') return null
    val next = text.getOrNull(start + 1) ?: return null
    val closing = when {
        first == '\\' && next == '[' -> "\\]"
        first == '\\' && next == '(' -> "\\)"
        first == '$' && text.getOrNull(start - 1) != '$' -> if (next == '$') "$$" else "$"
        else -> return null
    }
    if (escapedDelimiter(text, start)) return null
    val display = closing == "$$" || closing == "\\]"
    val begin = start + closing.length
    if (closing == "$" && next.isWhitespace()) return null
    val limit = minOf(text.length, begin + if (display) 8192 else 1024)
    var i = begin
    while (i < limit) {
        val c = text[i]
        if (!display && (c == '\n' || c == '\r' || c == '`')) return null
        if (text.startsWith(closing, i) && !escapedDelimiter(text, i)) {
            val end = i + closing.length
            if (i == begin) return null
            if (closing == "$") {
                // Keep prices like "$5 and $10" literal while allowing "值$x$为" and "$2 + 2$".
                if (text[i - 1].isWhitespace() || text.getOrNull(end)?.isDigit() == true ||
                    text.getOrNull(end) == '$') return null
            }
            val tex = text.substring(begin, i).trim()
            if (tex.isEmpty()) return null
            return RichMathSpan(tex, end, display)
        }
        i++
    }
    return null
}

private fun escapedDelimiter(text: String, index: Int): Boolean {
    var pos = index
    while (pos > 0 && text[pos - 1] == '\\') pos--
    return (index - pos) % 2 == 1
}
