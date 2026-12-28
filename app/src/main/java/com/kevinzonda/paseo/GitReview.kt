package com.kevinzonda.paseo

import androidx.compose.runtime.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal data class ReviewKey(
    val owner: WorkspaceKey,
    val agent: String,
    val mode: String,
    val baseRef: String? = null,
)

// Keep local and remote branches with the same name distinct in both the diff and the draft.
internal fun Json.reviewBaseRef(): String? =
    (if (has("comparisonBaseRef")) str("comparisonBaseRef") else str("baseRefExact", str("baseRef")))
        .takeIf { it.isNotBlank() }

internal fun reviewCompare(mode: String, baseRef: String?): Json =
    json("mode" to mode, "baseRef" to baseRef?.takeIf { mode == "base" && it.isNotBlank() })

internal data class ReviewLine(
    val path: String,
    val type: String,
    val content: String,
    val old: Int?,
    val new: Int?,
) {
    val number get() = if (type == "remove") old else new
    val side get() = if (type == "remove") "old" else "new"
    val location get() = ui("{0}（{1}第 {2} 行）", path, if (side == "old") ui("旧") else ui("新"), number)

    fun context() = json(
        "oldLineNumber" to (old ?: Json.NULL),
        "newLineNumber" to (new ?: Json.NULL),
        "type" to type,
        "content" to content,
    )
}

internal fun reviewHunks(file: Json): List<List<ReviewLine>> {
    val path = file.str("path")
    return file.rows("hunks").map { hunk ->
        var old = hunk.optInt("oldStart")
        var new = hunk.optInt("newStart")
        hunk.rows("lines").map { row ->
            val type = row.str("type")
            val before = if (type == "remove" || type == "context") old++ else null
            val after = if (type == "add" || type == "context") new++ else null
            ReviewLine(
                path, type, row.optString("content", ""),
                before?.takeIf { it > 0 }, after?.takeIf { it > 0 },
            )
        }
    }
}

// Instance identity distinguishes a new edit from an in-flight submission with the same text.
internal class ReviewComment(val line: ReviewLine, val body: String, val context: String? = null)

internal fun reviewMessage(count: Int): String =
    if (count == 1) ui("请处理附件中的 1 条代码审阅意见。")
    else ui("请处理附件中的 {0} 条代码审阅意见。", displayCount(count))

internal class ReviewDraft {
    var comments by mutableStateOf(emptyMap<ReviewLine, ReviewComment>())
        private set

    fun save(line: ReviewLine, body: String, files: List<Json>? = null) {
        if (line.number == null || line.path.isBlank() || body.isBlank()) return
        val comment = ReviewComment(line, body.trim())
        val context = files?.let { reviewContexts(it, mapOf(line to comment))[line]?.toString() }
        comments += line to ReviewComment(line, comment.body, context ?: comments[line]?.context)
    }

    fun remove(sent: Collection<ReviewComment>) {
        comments = comments.filterValues { it !in sent }
    }
}

// Only attach a comment if its original numbered line still exists in the latest diff.
internal fun reviewContexts(files: List<Json>, comments: Map<ReviewLine, ReviewComment>): Map<ReviewLine, Json> {
    val paths = comments.keys.mapTo(mutableSetOf()) { it.path }
    return buildMap {
        for (file in files) {
            if (file.str("path") !in paths) continue
            for (hunk in reviewHunks(file)) {
                val header = hunk.firstOrNull { it.type == "header" }?.content ?: "@@"
                hunk.forEachIndexed { index, line ->
                    if (line !in comments) return@forEachIndexed
                    val around = hunk.subList(maxOf(index - 3, 0), minOf(index + 4, hunk.size))
                    val context = json(
                        "hunkHeader" to header,
                        "targetLine" to line.context(),
                        "lines" to JSONArray(around.filter { it.number != null }.map { it.context() }),
                    )
                    val anchor = comments.getValue(line).context
                    if (anchor == null || anchor == context.toString()) put(line, context)
                }
            }
        }
    }
}

// Re-read immediately before submission. A stale target must never reduce the count
// already confirmed by the user or attach a comment to a different surrounding block.
internal fun Json.verifiedContexts(
    sent: List<ReviewComment>, displayed: Map<ReviewLine, Json>,
): Map<ReviewLine, Json>? {
    val files = commitFiles() ?: return null
    val latest = reviewContexts(files, sent.associateBy { it.line })
    return latest.takeIf {
        sent.all { comment ->
            val line = comment.line
            line in latest && latest.getValue(line).toString() == displayed[line]?.toString()
        }
    }
}

internal fun ReviewKey.attachment(sent: List<ReviewComment>, contexts: Map<ReviewLine, Json>) =
    json(
        "type" to "review",
        "mimeType" to "application/paseo-review",
        "cwd" to owner.cwd,
        "mode" to mode,
        "baseRef" to (baseRef?.takeIf { mode == "base" } ?: Json.NULL),
        "comments" to JSONArray(sent.map { comment ->
            val line = comment.line
            json(
                "filePath" to line.path,
                "side" to line.side,
                "lineNumber" to line.number,
                "body" to comment.body,
                "context" to contexts.getValue(line),
            )
        }),
    )

internal fun Json.reviewWriteAllowed() =
    !has("permissions") || "workspace.write" in values("permissions")

internal fun ReviewKey.matches(agentRow: Json?): Boolean =
    agent.isNotBlank() && agentRow?.id == agent && agentRow.str("workspaceId") == owner.workspace &&
        (owner.workspace.isNotBlank() || agentRow.cwd == owner.cwd) &&
        agentRow.str("archivedAt").isBlank()

internal fun discardPaths(info: Json, mode: String, file: Json): List<String>? {
    if (mode != "uncommitted" || !info.reviewWriteAllowed() ||
        info.obj("features").opt("checkoutDiscardChanges") != true
    ) return null
    val oldPath = if (file.has("oldPath")) file.opt("oldPath") as? String ?: return null else null
    val paths = listOfNotNull(file.str("path"), oldPath).distinct()
    // Pass exact repo-relative names, including both ends of a rename. Never normalize a path
    // for a destructive operation, as that could redirect it to a different file.
    return paths.takeIf {
        it.all { path ->
            path.isNotBlank() && path.none { ch -> ch.isISOControl() } &&
                workspacePath(path, "") == path
        }
    }
}

// Binary, oversized and legacy no-hunk entries can represent different bytes with identical
// diff JSON. Capture a lightweight host revision for each path before showing confirmation.
internal fun Json.needsDiscardRevision() =
    str("status", "ok") != "ok" || rows("hunks").isEmpty()

internal data class DiscardVersion(val revision: String?)

internal fun discardVersion(path: String, version: Json): DiscardVersion {
    if (version.str("path") == path) {
        when (version.str("status")) {
            "missing" -> return DiscardVersion(null)
            "ready" -> version.str("revision").takeIf { it.isNotBlank() }?.let { return DiscardVersion(it) }
        }
    }
    error(ui("无法核对文件版本，请在主机上检查后再放弃改动"))
}

internal suspend fun Daemon.discardVersions(cwd: String, paths: List<String>): Map<String, DiscardVersion> =
    paths.associateWith { path ->
        // A one-shot subscription supplies metadata without reading an entire large file.
        withContext(NonCancellable) {
            val reply = rpc("fs.file.subscribe.request", json("cwd" to cwd, "path" to path), timeout = 8000)
            try {
                discardVersion(path, reply.obj("initial"))
            } finally {
                release(reply.str("subscriptionId"))
            }
        }
    }

internal fun verifiedDiscard(
    info: Json,
    key: ReviewKey,
    file: Json,
    snapshot: Json,
    expected: Map<String, DiscardVersion> = emptyMap(),
    actual: Map<String, DiscardVersion> = emptyMap(),
): Json {
    val paths = checkNotNull(discardPaths(info, key.mode, file)) { ui("当前主机不允许放弃改动") }
    val files = checkNotNull(snapshot.commitFiles()) { ui("改动已变化，请刷新后重新确认") }
    val current = files.singleOrNull { it.str("path") == paths.first() }
    if (file.needsDiscardRevision()) {
        check(expected.keys == paths.toSet() && expected == actual &&
            (expected.getValue(paths.first()).revision == null) == file.optBoolean("isDeleted")
        ) { ui("改动已变化，请刷新后重新确认") }
    }
    check(current != null &&
        current.toString() == file.toString() &&
        files.none { other ->
            other !== current && paths.any { path ->
                other.str("path") == path || other.str("oldPath") == path ||
                    other.str("path").startsWith("$path/")
            }
        }
    ) { ui("改动已变化，请刷新后重新确认") }
    return json("cwd" to key.owner.cwd, "paths" to JSONArray(paths))
}

internal suspend fun Daemon.readReviewDiff(cwd: String, mode: String, info: Json, baseRef: String? = null): Json {
    val fields = json("cwd" to cwd, "compare" to reviewCompare(mode, baseRef))
    if (info.obj("features").optBoolean("ownedSubscriptions"))
        return rpc("checkout.diff.get.request", fields)
    val id = uuid()
    return withContext(NonCancellable) {
        try {
            rpc("subscribe_checkout_diff_request", fields.put("subscriptionId", id))
        } finally {
            runCatching { send("unsubscribe_checkout_diff_request", json("subscriptionId" to id)) }
        }
    }
}
