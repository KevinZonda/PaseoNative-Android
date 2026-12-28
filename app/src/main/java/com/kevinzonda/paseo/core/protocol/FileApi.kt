package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val FILE_PREVIEW_LIMIT = 2 * 1024 * 1024

internal fun exceedsPreview(size: Long) = size > FILE_PREVIEW_LIMIT

// Files opened in the editor always use the bounded, non-binary preview protocol.
// Known media uses the authenticated transfer path instead.
internal class WorkspaceFileSnapshot(
    val data: Json,
    val tooLarge: Boolean = exceedsPreview(data.optLong("size")),
) {
    val kind = data.str("kind")
    val mimeType = data.str("mimeType")
    val size = data.optLong("size")
    val truncated = data.optBoolean("truncated")
    val text get() = data.optString("content", "")
    val completeText get() = kind == "text" && !tooLarge && !truncated && !data.isNull("content")
    val editable get() = completeText && text.length < 400000 && data.str("modifiedAt").isNotEmpty()
}

internal fun Json.workspaceFileSnapshot(): WorkspaceFileSnapshot {
    val file = obj("file")
    return WorkspaceFileSnapshot(file, optBoolean("tooLarge") || exceedsPreview(file.optLong("size")))
}

private fun previewFields(cwd: String, path: String, mode: String) = json(
    "cwd" to cwd, "path" to path, "mode" to mode,
    "acceptBinary" to false, "maxBytes" to FILE_PREVIEW_LIMIT,
)

internal suspend fun Daemon.readWorkspaceFile(cwd: String, path: String): WorkspaceFileSnapshot =
    try {
        rpc("file_explorer_request", previewFields(cwd, path, "file")).workspaceFileSnapshot()
    } catch (e: IOException) {
        // Some hosts reject oversized reads before returning file metadata.
        if (e.message?.contains("too large", ignoreCase = true) != true) throw e
        WorkspaceFileSnapshot(Json(), tooLarge = true)
    }

internal fun workspacePath(raw: String, cwd: String): String? {
    val root = cwd.replace('\\', '/').trimEnd('/') + "/"
    val normalized = raw.replace('\\', '/').trimEnd('/')
    val windows = root.getOrNull(1) == ':' || root.startsWith("//")
    val path =
        if (normalized.startsWith(root, ignoreCase = windows)) normalized.drop(root.length)
        else normalized.removePrefix("./")
    if (
        path.isEmpty() ||
            path.startsWith('/') ||
            path.getOrNull(1) == ':' ||
            path.any { it == '\u0000' } ||
            path.split('/').any { it.isEmpty() || it == "." || it == ".." }
    )
        return null
    return path
}

internal data class ExplorerEntry(
    val path: String,
    val directory: Boolean,
    val size: Long,
    val modified: String,
) {
    val name = path.substringAfterLast('/')
    val parent = path.substringBeforeLast('/', ".")
    val hidden = path.split('/').any { it.startsWith('.') }

    fun asJson() =
        json("path" to path, "name" to name, "kind" to if (directory) "directory" else "file")
}

internal fun normalizeEntries(rows: List<Json>, cwd: String, parent: String? = null) =
    rows
        .mapNotNull { row ->
            val path = workspacePath(row.str("path"), cwd) ?: return@mapNotNull null
            if (parent != null && path.substringBeforeLast('/', ".") != parent)
                return@mapNotNull null
            if (row.str("kind") !in listOf("file", "directory")) return@mapNotNull null
            ExplorerEntry(
                path,
                row.str("kind") == "directory",
                row.optLong("size"),
                row.str("modifiedAt"),
            )
        }
        .distinctBy { it.path }

internal suspend fun Daemon.listWorkspaceEntries(cwd: String, path: String, tree: Boolean): List<ExplorerEntry> {
    val fields = if (tree) json("cwd" to cwd, "path" to path, "mode" to "list")
        else previewFields(cwd, path, "list")
    val directory = rpc("file_explorer_request", fields).optJSONObject("directory")
    if (tree && directory == null) error(ui("当前主机不支持读取目录"))
    return withContext(Dispatchers.Default) {
        normalizeEntries(directory?.rows("entries").orEmpty(), cwd, path)
    }
}

internal data class WorkspacePathSuggestion(val path: String, val directory: Boolean)

// Mentions accept daemon paths verbatim, including older hosts' directory-only answers.
// File search below instead requires workspace-relative paths and full entry metadata.
internal fun Json.workspacePathSuggestions(): List<WorkspacePathSuggestion> =
    rows("entries").map { WorkspacePathSuggestion(it.str("path"), it.str("kind") == "directory") }
        .ifEmpty { values("directories").map { WorkspacePathSuggestion(it, true) } }

private suspend fun Daemon.workspaceSuggestions(
    cwd: String, query: String, includeDirectories: Boolean, limit: Int, fuzzy: Boolean = false,
) = rpc(
    "directory_suggestions_request",
    json(
        "cwd" to cwd, "query" to query, "includeFiles" to true,
        "includeDirectories" to includeDirectories, "limit" to limit,
        "matchMode" to if (fuzzy) "fuzzy" else null,
    ),
)

internal suspend fun Daemon.suggestWorkspacePaths(cwd: String, query: String): List<WorkspacePathSuggestion> =
    workspaceSuggestions(cwd, query, includeDirectories = true, limit = 12, fuzzy = true)
        .workspacePathSuggestions()

internal suspend fun Daemon.findWorkspaceFiles(
    cwd: String, query: String, includeDirectories: Boolean = true,
): List<ExplorerEntry> {
    val reply = workspaceSuggestions(cwd, query, includeDirectories, limit = 100)
    check(reply.has("entries")) { ui("当前主机不支持文件搜索") }
    val entries = normalizeEntries(reply.rows("entries"), cwd)
    return if (includeDirectories) entries else entries.filterNot { it.directory }
}

internal fun workspaceWriteRequest(cwd: String, path: String, content: String, base: Json) = json(
    "cwd" to cwd,
    "path" to path,
    "content" to content,
    "expectedModifiedAt" to base.getString("modifiedAt"),
    "expectedRevision" to base.str("revision").ifBlank { null },
)

internal class WorkspaceWriteConflict : IOException()

internal fun Json.ensureWorkspaceWrite() {
    val result = getJSONObject("result")
    when (result.str("status")) {
        "written" -> Unit
        "conflict" -> throw WorkspaceWriteConflict()
        else -> throw IOException(result.str("error", ui("写入未成功")))
    }
}

internal suspend fun Daemon.writeWorkspaceFile(request: Json) {
    rpc("fs.file.write.request", request)
}

internal enum class EntryOperation(val method: String) {
    Rename("fs.entry.rename.request"),
    Duplicate("fs.entry.duplicate.request"),
    Delete("fs.entry.delete.request"),
}

internal suspend fun Daemon.changeWorkspaceEntry(
    cwd: String, path: String, operation: EntryOperation, name: String?,
) {
    rpc(operation.method, json("cwd" to cwd, "path" to path, "name" to name))
}

internal suspend fun Daemon.createWorkspaceEntry(cwd: String, parent: String, kind: String, name: String) {
    rpc("fs.entry.create.request", json("cwd" to cwd, "parentPath" to parent, "kind" to kind, "name" to name))
}
