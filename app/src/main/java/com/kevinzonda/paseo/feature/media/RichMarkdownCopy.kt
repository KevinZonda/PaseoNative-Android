package com.kevinzonda.paseo.feature.media

// Media labels (including a file name or an image's alt text) belong to the preview.
// Only the same inline projection used for display can tell those apart from literal code,
// ordinary links, reference links and file names that remain in a paragraph.
internal fun MdBlock.hasCopyableContent(): Boolean = when (this) {
    MdBlock.Rule -> false
    is MdBlock.Fence -> code.isNotBlank()
    is MdBlock.Group -> children.any { it.hasCopyableContent() }
    is MdBlock.Table -> source.lineSequence().withIndex().any { (index, line) ->
        index != 1 && line.any { it != '|' && !it.isWhitespace() }
    }
    is MdBlock.Body -> mdPieces(runs, cwd = "").any { it !is MdPiece.Preview }
}

// Don't build another large parse tree for an embedded image just to decide whether to
// offer Copy. Keep the destination type and surrounding syntax, never alter the copied source.
private val largeImagePayload = Regex("""(?i)(data:image/[a-z0-9+.-]+;base64,)[a-z0-9+/=]{4096,}""")

/** For completed replies. Run off the UI thread, like RichMarkdown's own parser. */
internal fun hasCopyableMarkdown(source: String, page: MdPage? = null): Boolean {
    val first = source.indexOfFirst { !it.isWhitespace() }
    if (first == -1) return false
    // Prose starting with a letter is already a positive match unless it may start a GFM URL.
    if (source[first].isLetter() && !source.startsWith("http", first, ignoreCase = true) &&
        !source.startsWith("www.", first, ignoreCase = true)
    ) return true
    if (page != null && source.length <= BLOCK_CLIP_LIMIT) return page.blocks.any { it.hasCopyableContent() }
    val input = if (source.length > BLOCK_CLIP_LIMIT && source.contains("data:image/", ignoreCase = true))
        largeImagePayload.replace(source, "$1AAAA")
    else source
    return RichMarkdownParser().update(input, streaming = false).blocks.any { it.hasCopyableContent() }
}
