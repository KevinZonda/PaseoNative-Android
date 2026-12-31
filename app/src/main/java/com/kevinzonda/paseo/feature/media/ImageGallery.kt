package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.compositionLocalOf
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.core.protocol.exceedsPreview
import com.kevinzonda.paseo.core.protocol.listWorkspaceEntries
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.protocol.workspacePath
import com.kevinzonda.paseo.feature.files.ExplorerSort
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.files.sortedEntries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Only transcript rows provide a history. Each child agent uses its own timeline.
internal val LocalImageHistory = compositionLocalOf<ImageHistory?> { null }

internal class ImageHistory(private val anchor: String, private val entries: () -> List<Entry>) {
    fun expand(cwd: String, initial: List<ImageTile>): suspend () -> List<ImageTile> {
        // Snapshot on tap. Streaming updates must neither invalidate every thumbnail
        // during composition nor change the page order under an active swipe.
        val snapshot = entries()
        return {
            withContext(Dispatchers.Default) {
                transcriptImagePages(snapshot, anchor, cwd, initial) { ensureActive() }
            }
        }
    }
}

internal fun transcriptImagePages(
    entries: List<Entry>, anchor: String, cwd: String, initial: List<ImageTile>,
    checkActive: () -> Unit = {},
): List<ImageTile> {
    val index = entries.indexOfFirst { it.id == anchor }
    if (index < 0) return initial
    return buildList {
        entries.forEachIndexed { i, entry ->
            checkActive()
            when {
                i == index -> addAll(initial)
                entry.type == "user_message" -> {
                    val images = entry.item.rows("images")
                    if (images.isEmpty()) return@forEachIndexed
                    for (source in uploadedImageSources(images, cwd, local = true)) {
                        if (source.target.kind != RichKind.IMAGE || source.target.raw.isBlank()) continue
                        add(ImageTile(source.target, source.label, viewerOnly = true,
                            uploadId = source.uploadId, local = source.local))
                    }
                }
                // Explicit links and GFM autolinks can both render images. The parser
                // filters out code samples and blocked references just as in the chat.
                entry.type == "assistant_message" && entry.text.mayContainImageLink() -> {
                    val blocks = RichMarkdownParser(checkActive).update(entry.text, streaming = false).blocks
                    addAll(markdownImagePages(blocks, cwd, opened = null, messageId = entry.id))
                }
            }
        }
    }
}

private fun String.mayContainImageLink() =
    '[' in this || '<' in this || "://" in this || contains("www.", ignoreCase = true)

internal fun PaseoModel.folderGallery(opened: ImageTile, tree: Boolean): (suspend () -> List<ImageTile>)? {
    val host = active?.uid ?: return null
    val cwd = richCwd
    val client = daemon
    if (rich.refused || !info.workspaceAllows("workspace.read") || client != null && client.host.uid != host)
        return null
    val target = opened.target
    if (cwd.isBlank() || target.external || target.outside || target.kind != RichKind.IMAGE ||
        workspacePath(target.path, cwd) != target.path) return null
    val parent = target.path.substringBeforeLast('/', ".")
    val key = WorkspaceKey(host, workspaceId, cwd)
    val position = if (tree) explorer.position(key) else null
    val sort = position?.sort ?: ExplorerSort.Name
    val descending = position?.descending ?: false
    val hidden = position?.hidden ?: true
    val cached = if (tree) explorer.snapshot(key).folders[parent]?.entries else null
    return {
        // Search results and the standalone Files screen may not have a loaded tree.
        // Fetch directory metadata only. Each full-size image is still read on demand.
        val entries = cached ?: client?.listWorkspaceEntries(cwd, parent, tree).orEmpty()
        withContext(Dispatchers.Default) {
            folderImagePages(entries, cwd, opened, sort, descending, hidden)
        }
    }
}

internal fun folderImagePages(
    entries: List<ExplorerEntry>, cwd: String, opened: ImageTile,
    sort: ExplorerSort, descending: Boolean, hidden: Boolean,
): List<ImageTile> {
    val path = opened.target.path
    val parent = path.substringBeforeLast('/', ".")
    val pages = sortedEntries(entries, sort, descending, hidden).mapNotNull { entry ->
        if (entry.directory || entry.parent != parent || exceedsPreview(entry.size)) return@mapNotNull null
        if (entry.path == path) return@mapNotNull opened
        val target = workspaceMediaTarget(entry.path, cwd) ?: return@mapNotNull null
        if (target.kind != RichKind.IMAGE || target.path != entry.path) return@mapNotNull null
        ImageTile(target, entry.name, viewerOnly = true, workspace = true)
    }
    return if (opened in pages) pages else listOf(opened)
}
