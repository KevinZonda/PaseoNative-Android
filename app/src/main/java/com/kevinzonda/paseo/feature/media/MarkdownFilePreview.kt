package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.BusyLine
import com.kevinzonda.paseo.feature.chat.TranscriptBox
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.files.rememberFilePosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun isMarkdownDocument(name: String, mime: String = ""): Boolean =
    name.endsWith(".md", true) || name.endsWith(".markdown", true) ||
        mime.substringBefore(';').trim().lowercase() in setOf("text/markdown", "text/x-markdown")

private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

// Rebase the raw destination before the shared rich link validator runs. The host cwd,
// path traversal checks, URL decoding and confirmation for external resources stay intact.
internal fun markdownFileRuns(runs: List<MdRun>, path: String): List<MdRun> {
    if (runs.none { it.url != null }) return runs
    val folder = path.replace('\\', '/').substringBeforeLast('/', "")
    val base = when {
        path.startsWith('/') || scheme.containsMatchIn(folder) -> "$folder/"
        folder.isEmpty() -> return runs
        else -> "./$folder/"
    }
    val escaped = base.replace("%", "%25").replace("#", "%23")
    return runs.map { run ->
        val raw = run.url ?: return@map run
        val link = raw.trim().removeSurrounding("<", ">")
        when {
            link.isEmpty() || link.startsWith('#') || link.startsWith('/') || link.startsWith('\\') ||
                link.startsWith("~/") || link.startsWith("www.", true) || scheme.containsMatchIn(link) -> run
            else -> run.copy(url = (if (run.explicit) escaped else base) + link)
        }
    }
}

internal fun markdownFileBlocks(text: String, path: String, checkActive: () -> Unit = {}): List<MdBlock> {
    // GFM needs LF blank lines to separate paragraphs, tables and lists. Leave the
    // original bytes untouched for the source editor and file download.
    val raw = text.removePrefix("\uFEFF")
    val normalized = if ('\r' in raw) raw.replace("\r\n", "\n").replace('\r', '\n') else raw
    val page = RichMarkdownParser(checkActive).update(normalized, streaming = false)
    fun rebase(block: MdBlock): MdBlock {
        checkActive()
        return when (block) {
            is MdBlock.Body -> block.copy(runs = markdownFileRuns(block.runs, path))
            is MdBlock.Group -> block.copy(children = block.children.map(::rebase))
            else -> block
        }
    }
    // Let a long top-level list scroll one item at a time. Keep nested list indentation.
    val rows = buildList<MdBlock> {
        for (block in page.blocks) {
            if (block is MdBlock.Group && block.marker == null && !block.quote)
                block.children.mapTo(this, ::rebase)
            else add(rebase(block))
        }
    }
    return splitLongMarkdownBodies(rows).blocks
}

@Composable
internal fun MarkdownFilePreview(m: PaseoModel, path: String, text: String) {
    val cwd = m.richCwd
    var parsed by remember(path, text) { mutableStateOf<List<MdBlock>?>(null) }
    LaunchedEffect(path, text) {
        parsed = withContext(Dispatchers.Default) { markdownFileBlocks(text, path) { ensureActive() } }
    }
    val blocks = parsed ?: return BusyLine(Modifier.fillMaxWidth())
    val links = remember(m, cwd, path) { MarkdownLinks(cwd, path) { openRichLink(m, it) } }
    // Preview positions count rendered blocks. Keep them independent of source line numbers.
    val state = rememberFilePosition(m, "\u0000markdown:$path", 0, blocks.size)
    WithMarkdownGallery(cwd, blocks, "markdown:$path") {
        TranscriptBox(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(blocks.size) { index ->
                    TranscriptSelection(Modifier.fillMaxWidth()) {
                        MarkdownRow(links, blocks[index], m.font, 0, false, { piece ->
                            if (piece.target.kind == RichKind.IMAGE) RichImage(m, piece.target, piece.label)
                            else RichMedia(m, piece.target, piece.label)
                        }, index, null)
                    }
                }
            }
        }
    }
}
