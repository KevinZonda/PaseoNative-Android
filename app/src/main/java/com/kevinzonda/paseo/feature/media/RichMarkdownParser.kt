package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.Immutable
import com.kevinzonda.paseo.core.TailSnapshot
import kotlinx.coroutines.CancellationException
import org.intellij.markdown.MarkdownElementTypes as E
import org.intellij.markdown.MarkdownTokenTypes as T
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes as G
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as GT
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.EmptyStreamingMarkdownFile
import org.intellij.markdown.parser.LinkMap

@Immutable
internal data class MdRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val mark: Boolean = false,
    val code: Boolean = false,
    val url: String? = null,
    val image: Boolean = false,
    val math: Boolean = false,
    val display: Boolean = false,
    val explicit: Boolean = true,
    val linkStart: Int = -1,
)

@Immutable
internal sealed interface MdBlock {
    data class Body(val runs: List<MdRun>, val heading: Int = 0) : MdBlock
    data class Fence(val code: String, val language: String, val open: Boolean) : MdBlock
    data class Table(val source: String) : MdBlock
    data class Group(
        val children: List<MdBlock>,
        val marker: String? = null,
        val quote: Boolean = false,
        val quoteBody: String? = null,
    ) : MdBlock
    data object Rule : MdBlock
}

@Immutable
internal data class MdPage(val blocks: List<MdBlock>)

internal fun String.isPlainMarkdown(start: Int): Boolean {
    for (i in start until length) {
        if (!this[i].isLetterOrDigit() && this[i] !in " ,!?，。！？、：；") return false
    }
    return true
}

/** One serial collector per message. The daemon delivers cumulative text snapshots, not deltas.
 * Never share the mutable parser / AST with composition. Only immutable projections escape. */
internal class RichMarkdownParser(private val checkActive: () -> Unit = {}) {
    private val token = object : CancellationToken {
        override fun checkCancelled() = checkActive()
    }
    private fun newFile() = EmptyStreamingMarkdownFile(GFMFlavourDescriptor(), token)
    private var file = newFile()
    private var parsed = 0
    private var head = emptyList<MdBlock>()
    private val links = mutableMapOf<String, String>()
    private var previous = ""
    private var previousStreaming = false
    private var page = MdPage(emptyList())
    private var literalStart = -1

    private fun reset() {
        file = newFile()
        parsed = 0
        head = emptyList()
        links.clear()
        previous = ""
        literalStart = -1
    }

    fun update(source: String, streaming: Boolean): MdPage {
        if (source == previous && streaming == previousStreaming) return page
        return try {
            render(source, streaming)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fallback(source)
        } catch (_: StackOverflowError) {
            // Malformed deeply nested prose should stay selectable even if the parser cannot handle it.
            fallback(source)
        }
    }

    private fun fallback(source: String): MdPage {
        reset()
        page = MdPage(listOf(MdBlock.Body(listOf(MdRun(source)))))
        return page
    }

    // The streaming parser re-lexes the entire unstable tail on append. Only bypass it for
    // a single top-level literal whose existing projection exactly matches the source.
    private fun literalOffset(node: ASTNode?, block: MdBlock?, source: String): Int {
        if (node == null || node.endOffset != source.length) return -1
        val start = node.startOffset
        if (node.type == E.PARAGRAPH && block is MdBlock.Body && source.isPlainMarkdown(start)) {
            val run = block.runs.singleOrNull() ?: return -1
            if (run.text.length == source.length - start && source.startsWith(run.text, start)) return start
        }
        if (node.type == E.CODE_FENCE && block is MdBlock.Fence && block.open &&
            (start == 0 || source[start - 1] == '\n') && (source[start] == '`' || source[start] == '~')
        ) {
            val content = source.indexOf('\n', start) + 1
            if (content > 0 && content + block.code.length == source.length &&
                source.startsWith(block.code, content)
            ) return content
        }
        return -1
    }

    private fun extendLiteral(source: String): MdBlock? {
        checkActive()
        val start = previous.length
        return when (val block = page.blocks.last()) {
            is MdBlock.Body -> if (source.isPlainMarkdown(start))
                MdBlock.Body(listOf(MdRun(source.substring(literalStart)))) else null
            is MdBlock.Fence -> {
                // A delimiter can close the fence. Let GFM normalize CRLF and handle split markers.
                for (i in start until source.length) if (source[i] in "`~\r") return null
                block.copy(code = source.substring(literalStart))
            }
            else -> null
        }
    }

    private fun render(source: String, streaming: Boolean): MdPage {
        if (!source.startsWith(previous)) reset()
        if (streaming && literalStart >= 0) extendLiteral(source)?.let {
            previous = source
            page = snapshot(listOf(it))
            return page
        }
        // Catch up all deferred text when markup arrives or the message settles.
        if (source.length > file.endOffset) file.append(source.substring(file.endOffset))
        val stable = file.stableChildren
        val tail = file.unstableTail
        // Forward references can change already displayed paragraphs. Never publish a destination
        // from an unfinished definition. Re-project the prefix only when the definition map changes.
        val oldCount = links.size
        for (i in parsed until stable.size) collectDefinitions(stable[i], source, links)
        val allLinks = if (streaming) links else links.toMutableMap().also { map ->
            tail.forEach { collectDefinitions(it, source, map) }
        }
        val projector = MarkdownBlocks(source, allLinks, checkActive)
        if (oldCount != links.size || allLinks.size != links.size || !previousStreaming) {
            head = emptyList()
            parsed = 0
        }
        // Published pages retain the prefix, so only replace it when more blocks settle.
        if (parsed < stable.size) {
            head = buildList {
                addAll(head)
                for (i in parsed until stable.size) projector.block(stable[i], false)?.let(::add)
            }
        }
        parsed = stable.size
        val current = tail.mapNotNull { projector.block(it, streaming) }
        literalStart = if (streaming) literalOffset(tail.singleOrNull(), current.singleOrNull(), source) else -1
        page = snapshot(current)
        previous = source
        previousStreaming = streaming
        return page
    }

    private fun snapshot(tail: List<MdBlock>) = MdPage(when {
        head.isEmpty() -> tail
        tail.isEmpty() -> head
        else -> TailSnapshot(head, tail)
    })
}

internal fun ASTNode.raw(text: String) = text.substring(startOffset, endOffset)
internal fun mdLabel(raw: String) = LinkMap.normalizeLabel(raw).toString()

// The parser can classify <https://…> and <C:/…> as an autolink inside a link.
internal fun ASTNode.linkDestination(source: String): String? =
    children.find { it.type == E.LINK_DESTINATION || it.type == E.AUTOLINK }?.raw(source)

private fun collectDefinitions(node: ASTNode, source: String, links: MutableMap<String, String>) {
    when (node.type) {
        E.LINK_DEFINITION -> {
            val label = node.children.find { it.type == E.LINK_LABEL }?.raw(source) ?: return
            val target = node.linkDestination(source) ?: return
            links.putIfAbsent(mdLabel(label), target)
        }
        E.BLOCK_QUOTE, E.ORDERED_LIST, E.UNORDERED_LIST, E.LIST_ITEM ->
            node.children.forEach { collectDefinitions(it, source, links) }
    }
}

private val headings = listOf(E.ATX_1, E.ATX_2, E.ATX_3, E.ATX_4, E.ATX_5, E.ATX_6)
private class MarkdownBlocks(
    private val text: String,
    private val links: Map<String, String>,
    private val checkActive: () -> Unit,
) {
    fun block(node: ASTNode, streaming: Boolean, depth: Int = 0, quoteDepth: Int = 0): MdBlock? {
        checkActive()
        if (depth > 18) return MdBlock.Body(listOf(MdRun(node.raw(text))))
        fun children(quotes: Int = quoteDepth) = node.children.mapNotNull { block(it, streaming, depth + 1, quotes) }
        return when (node.type) {
            T.EOL, T.WHITE_SPACE, E.LINK_DEFINITION, T.BLOCK_QUOTE, T.LIST_NUMBER,
            T.LIST_BULLET, GT.CHECK_BOX -> null
            T.HORIZONTAL_RULE -> MdBlock.Rule
            E.CODE_FENCE -> fence(node, streaming)
            E.CODE_BLOCK -> MdBlock.Fence(
                node.raw(text).lineSequence().joinToString("\n") { it.removePrefix("    ").removePrefix("\t") },
                "", false,
            )
            E.HTML_BLOCK -> MdBlock.Fence(node.raw(text), "html", streaming)
            G.TABLE -> MdBlock.Table(node.raw(text).replace(Regex("""(?m)^ {0,3}(?:> ?)+"""), ""))
            E.BLOCK_QUOTE -> {
                val blocks = children(quoteDepth + 1)
                // GFM alerts have their own node type. Only ordinary quotes get a local action.
                val body = if (blocks.any { it.hasCopyableContent() }) {
                    quoteMarkdown(node.raw(text), quoteDepth)
                } else null
                MdBlock.Group(blocks, quote = true, quoteBody = body)
            }
            E.UNORDERED_LIST, E.ORDERED_LIST -> MdBlock.Group(children())
            E.LIST_ITEM -> {
                val task = node.children.find { it.type == GT.CHECK_BOX }
                val number = node.children.find { it.type == T.LIST_NUMBER }
                val marker = when {
                    task != null -> if (task.raw(text).contains('x', true)) "☑" else "☐"
                    number != null -> number.raw(text).trim()
                    else -> "•"
                }
                MdBlock.Group(children(), marker)
            }
            E.PARAGRAPH, E.SETEXT_1, E.SETEXT_2, in headings -> {
                val content = node.children.find { it.type == T.ATX_CONTENT || it.type == T.SETEXT_CONTENT } ?: node
                val level = when (node.type) {
                    E.SETEXT_1 -> 1
                    E.SETEXT_2 -> 2
                    else -> headings.indexOf(node.type) + 1
                }
                val runs = mdInline(content, text, links, streaming && node.endOffset == text.length)
                MdBlock.Body(runs, level)
            }
            else -> MdBlock.Body(listOf(MdRun(node.raw(text))))
        }
    }

    private fun fence(node: ASTNode, streaming: Boolean): MdBlock.Fence {
        val lang = node.children.find { it.type == T.FENCE_LANG }?.raw(text)
            ?.trim()?.takeWhile { !it.isWhitespace() }?.lowercase().orEmpty()
        val closed = node.children.lastOrNull()?.type == T.CODE_FENCE_END
        val code = buildString {
            var seenHeader = false
            for (child in node.children) {
                when (child.type) {
                    T.EOL -> if (seenHeader) append('\n') else seenHeader = true
                    T.CODE_FENCE_CONTENT -> append(child.raw(text).removeSuffix("\r"))
                }
            }
            if (closed && endsWith('\n')) setLength(length - 1)
        }
        return MdBlock.Fence(code, lang, streaming && !closed)
    }
}

// A nested quote node starts at its own marker. Subsequent lines also include its ancestors'
// markers. Keep any deeper quotes, lazy continuation lines, indentation and inline markup intact.
private fun quoteMarkdown(raw: String, ancestors: Int): String = buildString {
    raw.lineSequence().forEachIndexed { index, line ->
        if (index > 0) append('\n')
        var start = 0
        for (level in 0..(if (index == 0) 0 else ancestors)) {
            var marker = start
            while (marker < line.length && (line[marker] == ' ' || line[marker] == '\t')) marker++
            if (line.getOrNull(marker) != '>') break
            start = marker + 1
            if (line.getOrNull(start) == ' ' || line.getOrNull(start) == '\t') start++
        }
        append(line, start, line.length)
    }
}
