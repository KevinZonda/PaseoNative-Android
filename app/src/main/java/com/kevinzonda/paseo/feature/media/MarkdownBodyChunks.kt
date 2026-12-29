package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.Immutable
import java.util.regex.Pattern

/** A display projection. Persisted reading anchors still refer to the original Markdown blocks. */
@Immutable
internal class MarkdownBodyChunks(
    val blocks: List<MdBlock>,
    private val sources: IntArray? = null,
) {
    fun sourceIndex(index: Int): Int = sources?.get(index) ?: index
    fun isContinuation(index: Int): Boolean =
        index > 0 && sources != null && sources[index] == sources[index - 1]
}

private const val MAX_BODY = 2048
private const val TARGET_BODY = 1792

// Only split a single prose run. A link, preview, inline formula or selection spanning
// several styles must keep its original run boundaries and its original interaction.
private fun MdBlock.longProse(): MdRun? {
    if (this !is MdBlock.Body || heading != 0) return null
    val run = runs.singleOrNull() ?: return null
    return run.takeIf {
        it.text.length > MAX_BODY && it.url == null && !it.image && !it.code && !it.math && !it.display
    }
}

internal fun splitLongMarkdownBodies(blocks: List<MdBlock>): MarkdownBodyChunks {
    if (blocks.none { it.longProse() != null }) return MarkdownBodyChunks(blocks)
    val output = ArrayList<MdBlock>(blocks.size)
    val sources = ArrayList<Int>(blocks.size)
    blocks.forEachIndexed { index, block ->
        val run = block.longProse()
        if (run == null) {
            output.add(block)
            sources.add(index)
        } else {
            var start = 0
            while (start < run.text.length) {
                val end = run.text.chunkEnd(start)
                output.add(MdBlock.Body(listOf(run.copy(text = run.text.substring(start, end)))))
                sources.add(index)
                start = end
            }
        }
    }
    return MarkdownBodyChunks(output, sources.toIntArray())
}

private val grapheme by lazy { Pattern.compile("\\X") }

private fun String.chunkEnd(start: Int): Int {
    if (length - start <= MAX_BODY) return length
    // Leave room for a useful final chunk. Prefer word boundaries or CJK punctuation.
    val limit = minOf(start + TARGET_BODY, length - 640)
    val cut = (limit downTo limit - 256).firstOrNull {
        this[it - 1] in " \t。！？；，、" && this[it] !in "\r\n"
    } ?: limit
    if (this[cut - 1].simpleCharacter() && this[cut].simpleCharacter()) return cut

    // Keep entire extended grapheme clusters together, including flags, combining marks
    // and ZWJ sequences. Even one cluster longer than the budget must make progress.
    val matcher = grapheme.matcher(this).region(start, length)
    var end = start
    while (end < cut && matcher.find()) {
        if (matcher.end() > cut && end > start) break
        end = matcher.end()
    }
    return end
}

private fun Char.simpleCharacter() = this in ' '..'~' || this in '\u4e00'..'\u9fff' || this in "。！？；，、"
