package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.ui
import org.intellij.markdown.MarkdownElementTypes as E
import org.intellij.markdown.MarkdownTokenTypes as T
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes as G
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as GT
import org.intellij.markdown.html.entities.Entities
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

private val escape = Regex("""\\([!-/:-@\[-`{-~])|&(?:#[xX][a-fA-F0-9]{1,6}|#\d{1,7}|[a-zA-Z][a-zA-Z0-9]{1,32});""")
private fun decode(raw: String): String {
    if ('\\' !in raw && '&' !in raw) return raw
    return escape.replace(raw) { match ->
        val s = match.value
        if (s.startsWith('\\')) return@replace s.drop(1)
        val cp = when {
            s.startsWith("&#x", ignoreCase = true) -> s.substring(3, s.lastIndex).toIntOrNull(16)
            s.startsWith("&#") -> s.substring(2, s.lastIndex).toIntOrNull()
            else -> Entities.map[s]
        }
        if (cp == null || !Character.isValidCodePoint(cp) || cp in 0xD800..0xDFFF || cp == 0) s
        else String(Character.toChars(cp))
    }
}

// Only candidates. The shared resource resolver makes the final decision about file locations,
// protocols, traversal and whether an implicit link is sufficiently path-like.
private val location = Regex(
    """(?<![\w./\\:@-])(?:[A-Za-z]:[/\\]|[/\\]|\.{1,2}[/\\]|[\w.-]++[/\\]|[\w-]++\.[a-zA-Z]{1,12}(?=[:#]))[^\s`<>"'()\[\]{}，。；：、！？]{0,1024}""",
)
private val pendingLink = Regex("""!?\[([^\[\]\r\n]{0,1024})]\([^)\r\n]{0,2048}$""")

internal fun markdownCellLine(text: String, cwd: String): MdPiece.Line? =
    mdPieces(mdCell(text), cwd, cell = true).firstOrNull() as? MdPiece.Line

internal fun mdCell(text: String): List<MdRun> {
    if (text.isBlank()) return listOf(MdRun(text))
    return try {
        val root = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
            .parseInline(E.PARAGRAPH, text, 0, text.length)
        mdInline(root, text)
    } catch (_: Exception) {
        listOf(MdRun(text))
    } catch (_: StackOverflowError) {
        listOf(MdRun(text))
    }
}

internal fun mdInline(
    node: ASTNode,
    text: String,
    links: Map<String, String> = emptyMap(),
    streaming: Boolean = false,
): List<MdRun> {
    val out = mutableListOf<MdRun>()
    fun literal(raw: String, style: MdRun, pending: Boolean = false) {
        if (raw.isEmpty()) return
        if (style.url != null) {
            out.add(style.copy(text = decode(raw)))
            return
        }
        var pos = 0
        if ('/' in raw || '\\' in raw || ':' in raw || '#' in raw) {
            for (match in location.findAll(raw)) {
                val path = match.value.trimEnd(',', '.', ';', ':', '!', '?')
                if (path.length <= 1 || path.startsWith('\\') ||
                    (pending && match.range.last == raw.lastIndex)) continue
                val start = match.range.first
                if (pos < start) out.add(style.copy(text = decode(raw.substring(pos, start))))
                out.add(style.copy(text = path, url = path, explicit = false))
                pos = start + path.length
            }
        }
        if (pos < raw.length) out.add(style.copy(text = decode(raw.substring(pos))))
    }

    fun prose(start: Int, end: Int, style: MdRun) {
        var pos = start
        var i = start
        while (i < end) {
            if (text[i] == '$' || text[i] == '\\') {
                val span = richMathSpanAt(text, i)
                if (span != null && span.endExclusive <= end) {
                    literal(text.substring(pos, i), style)
                    out.add(style.copy(text = span.tex, math = true, display = span.display))
                    i = span.endExclusive
                    pos = i
                    continue
                }
            }
            i++
        }
        literal(text.substring(pos, end), style, streaming && end == text.length)
    }

    // Use offsets (including spaces and punctuation) rather than treating each lexer token as a
    // separate text run. This keeps style spans compact and lets paths and TeX cross token boundaries.
    fun walk(parent: ASTNode, style: MdRun, start: Int, end: Int, depth: Int) {
        if (end <= start) return
        if (depth > 24) {
            out.add(style.copy(text = text.substring(start, end)))
            return
        }
        var pos = start
        for (child in parent.children) {
            if (child.startOffset < pos || child.endOffset > end) continue
            val type = child.type
            if (type !in semantic) continue
            prose(pos, child.startOffset, style)
            pos = child.endOffset
            val raw = child.raw(text)
            when (type) {
                E.CODE_SPAN -> {
                    val n = raw.takeWhile { it == '`' }.length
                    val code = raw.drop(n).dropLast(n).replace('\n', ' ').let {
                        if (it.startsWith(' ') && it.endsWith(' ') && it.isNotBlank()) it.drop(1).dropLast(1) else it
                    }
                    out.add(style.copy(text = code, code = true, url = style.url ?: code, explicit = style.url != null))
                }
                E.STRONG, E.EMPH, G.STRIKETHROUGH, G.HIGHLIGHT -> {
                    val inner = when (type) {
                        E.STRONG -> style.copy(bold = true)
                        E.EMPH -> style.copy(italic = true)
                        G.HIGHLIGHT -> style.copy(mark = true)
                        else -> style.copy(strike = true)
                    }
                    val n = if (type == E.EMPH || (type == G.STRIKETHROUGH && !raw.startsWith("~~"))) 1 else 2
                    walk(child, inner, child.startOffset + n, child.endOffset - n, depth + 1)
                }
                E.AUTOLINK, GT.GFM_AUTOLINK -> {
                    val label = raw.removeSurrounding("<", ">")
                    val dest = when {
                        type == GT.GFM_AUTOLINK && streaming && pos == text.length -> null
                        label.startsWith("www.", true) -> "https://$label"
                        else -> label
                    }
                    out.add(style.copy(text = label, url = style.url ?: dest))
                }
                E.INLINE_LINK, E.FULL_REFERENCE_LINK, E.SHORT_REFERENCE_LINK, E.IMAGE -> {
                    val image = type == E.IMAGE
                    val link = if (image) child.children.lastOrNull() ?: child else child
                    val label = link.children.find { it.type == E.LINK_LABEL }
                    val visible = link.children.find { it.type == E.LINK_TEXT } ?: label
                    val ref = label?.raw(text)?.takeUnless { it == "[]" } ?: visible?.raw(text)
                    val destination = link.linkDestination(text) ?: ref?.let { links[mdLabel(it)] }
                    if (destination.isNullOrBlank() || visible == null) {
                        out.add(style.copy(text = raw))
                    } else {
                        val url = decode(destination.removeSurrounding("<", ">"))
                        val title = visible.raw(text).removeSurrounding("[", "]")
                        if (image || title.isEmpty()) {
                            val alt = decode(title).ifEmpty { if (url.startsWith("data:", true)) ui("图片") else url }
                            out.add(style.copy(text = alt, image = image, url = url))
                        } else {
                            val begin = out.size
                            walk(visible, style.copy(url = url), visible.startOffset + 1, visible.endOffset - 1, depth + 1)
                            for (index in begin until out.size) {
                                out[index] = out[index].copy(linkStart = child.startOffset)
                            }
                        }
                    }
                }
                T.BLOCK_QUOTE -> if (text.getOrNull(pos) == ' ') pos++
                T.HARD_LINE_BREAK -> Unit // the immediately following EOL is retained
            }
        }
        prose(pos, end, style)
    }

    val start = node.startOffset
    val end = node.endOffset
    val pending = if (streaming && end > start) {
        val offset = maxOf(start, end - 3080)
        pendingLink.find(text.substring(offset, end))?.let { (it.range.first + offset) to it.groupValues[1] }
    } else null
    if (pending != null && node.children.none {
            it.type == E.CODE_SPAN && pending.first in it.startOffset until it.endOffset
        }) {
        walk(node, MdRun(""), start, pending.first, 0)
        out.add(MdRun(pending.second))
    } else {
        walk(node, MdRun(""), start, end, 0)
    }
    if (node.type == T.ATX_CONTENT && out.isNotEmpty()) {
        out[0] = out.first().let { it.copy(text = it.text.trimStart()) }
        out[out.lastIndex] = out.last().let { it.copy(text = it.text.trimEnd()) }
    }
    return out
}

private val semantic = setOf(
    E.CODE_SPAN, E.STRONG, E.EMPH, G.STRIKETHROUGH, G.HIGHLIGHT, E.AUTOLINK, GT.GFM_AUTOLINK,
    E.INLINE_LINK, E.FULL_REFERENCE_LINK, E.SHORT_REFERENCE_LINK, E.IMAGE, T.BLOCK_QUOTE, T.HARD_LINE_BREAK,
)
