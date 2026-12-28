package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.files.workspacePath
import com.kevinzonda.paseo.feature.media.RichLink
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

internal fun htmlFileChanged(previous: Json, next: Json): Boolean {
    if (next.str("status") == "error") return false
    if (next.str("status") == "missing") return true
    val revision = previous.str("revision")
    if (revision.isNotEmpty() && next.str("revision").isNotEmpty())
        return revision != next.str("revision")
    return previous.str("modifiedAt").isNotEmpty() && next.str("modifiedAt").isNotEmpty() &&
        previous.str("modifiedAt") != next.str("modifiedAt")
}

// Subscribe before consuming updates. Newer hosts assign the id in the response and
// may send an update immediately afterwards, before the suspended caller resumes.
internal suspend fun Daemon.observeHtmlFile(
    cwd: String, path: String, current: Json?, changed: () -> Unit,
) {
    val updates = Channel<Json>(64, BufferOverflow.DROP_OLDEST)
    var subscription: String? = null
    fileEvents.add(updates)
    try {
        val reply = withContext(NonCancellable) {
            rpc("fs.file.subscribe.request",
                json("cwd" to cwd, "path" to path), timeout = 8000)
        }
        subscription = reply.str("subscriptionId").ifBlank { return }
        currentCoroutineContext().ensureActive()
        var previous = reply.obj("initial")
        if (previous.str("status") == "error") return
        if (current != null && htmlFileChanged(current, previous)) changed()
        for (event in updates) {
            if (event.str("subscriptionId") != subscription) continue
            val next = event.obj("version")
            if (previous.str("status") == "missing" || htmlFileChanged(previous, next)) changed()
            previous = next
        }
    } finally {
        fileEvents.remove(updates)
        updates.close()
        release(subscription)
    }
}

internal fun downloadSize(rows: List<Json>, cwd: String, path: String): Long? =
    rows.firstOrNull { it.str("kind") == "file" && workspacePath(it.str("path"), cwd) == path }
        ?.optLong("size", -1L)?.takeIf { it >= 0 }

internal val RichLink.downloadParent get() = target.path.substringBeforeLast('/', ".")

// Sizes come from directory listings. Never list outside the workspace or fetch
// file contents before the user has confirmed the download.
internal suspend fun Daemon.downloadSize(link: RichLink): Long? {
    if (link.target.outside || host.uid != link.uid || link.cwd.isBlank()) return null
    val path = link.target.path
    val result = rpc(
        "file_explorer_request",
        json("cwd" to link.cwd, "path" to link.downloadParent, "mode" to "list"),
        timeout = 5000,
    )
    return withContext(Dispatchers.Default) {
        downloadSize(result.obj("directory").rows("entries"), link.cwd, path)
    }
}
