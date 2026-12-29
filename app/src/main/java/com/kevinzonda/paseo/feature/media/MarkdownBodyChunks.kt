package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.Immutable
import com.kevinzonda.paseo.core.TailSnapshot
import java.util.regex.Pattern

/** A display projection. Persisted reading anchors still refer to the original Markdown blocks. */
@Immutable
internal class MarkdownBodyChunks(
    val blocks: List<MdBlock>,
    private val sources: IntArray? = null,
) {
    val split get() = sources != null
    fun sourceIndex(index: Int): Int = sources?.get(index) ?: index
    fun isContinuation(index: Int): Boolean =
        index > 0 && sources != null && sources[index] == sources[index - 1]

    fun sharedPrefix(previous: MarkdownBodyChunks): Int {
        if (this === previous) return blocks.size
        if (!split && !previous.split && blocks is TailSnapshot && blocks.sharesAllButLast(previous.blocks))
            return blocks.size - 1
        var count = 0
        val common = minOf(blocks.size, previous.blocks.size)
        while (count < common && sourceIndex(count) == previous.sourceIndex(count) &&
            blocks[count] == previous.blocks[count]) count++
        return count
    }
}

private const val MAX_BODY = 2048
// Keep completed cuts fixed as more text arrives, with at least 640 characters
// for the final piece. A moving cut would reflow both sides of every append.
private const val TARGET_BODY = MAX_BODY - 640

// Only split a single prose run. A link, preview, inline formula or selection spanning
// several styles must keep its original run boundaries and its original interaction.
private fun MdBlock.longProse(): MdRun? {
    if (this !is MdBlock.Body || heading != 0) return null
    val run = runs.singleOrNull() ?: return null
    return run.takeIf {
        it.text.length > MAX_BODY && it.url == null && !it.image && !it.code && !it.math && !it.display
    }
}

internal fun splitLongMarkdownBodies(
    blocks: List<MdBlock>, previous: MarkdownBodyChunks? = null,
): MarkdownBodyChunks {
    if (previous != null && !previous.split && blocks is TailSnapshot &&
        blocks.sharesAllButLast(previous.blocks) && blocks.last().longProse() == null
    ) return MarkdownBodyChunks(blocks)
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
                val old = previous?.blocks?.getOrNull(output.size) as? MdBlock.Body
                val reused = old?.takeIf {
                    val part = it.runs.singleOrNull()
                    it.heading == 0 && part != null && part.text.length == end - start &&
                        run.text.regionMatches(start, part.text, 0, part.text.length) &&
                        part.copy(text = run.text) == run
                }
                output.add(reused ?: MdBlock.Body(listOf(run.copy(text = run.text.substring(start, end)))))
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
    val limit = start + TARGET_BODY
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
