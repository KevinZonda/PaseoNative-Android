package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.files.*
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.feature.media.tooLarge
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

// Freeze the revision the user edited before starting a write, even across a reconnect.
internal fun FileDraft.writeRequest(cwd: String, path: String) = json(
    "cwd" to cwd,
    "path" to path,
    "content" to field.text.toString(),
    "expectedModifiedAt" to base.getString("modifiedAt"),
    "expectedRevision" to base.str("revision").ifBlank { null },
)

internal fun PaseoModel.saveWorkspaceFile(key: Pair<WorkspaceKey, String>, draft: FileDraft) {
    val (owner, path) = key
    val client = daemon
    val edits = explorer.edits
    if (client == null || rich.refused || client.host.uid != owner.host ||
        active?.uid != owner.host || workspaceId != owner.workspace ||
        richCwd != owner.cwd || edits[key] !== draft || draft.saving
    ) {
        error = ui("请先连接并授权当前主机")
        return
    }
    val request = draft.writeRequest(owner.cwd, path)
    draft.saving = true
    act {
        try {
            client.rpc("fs.file.write.request", request)
            // The response may arrive after this screen closed or the editor changed.
            if (edits[key] === draft) edits.remove(key)
        } finally {
            draft.saving = false
        }
    }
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
