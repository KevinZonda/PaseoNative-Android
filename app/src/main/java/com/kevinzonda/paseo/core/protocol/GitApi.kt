package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.git.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun Daemon.checkoutStatus(cwd: String): Json =
    rpc("checkout_status_request", json("cwd" to cwd))

internal fun branchSuggestionFields(cwd: String, query: String, exact: Boolean, limit: Int) =
    json("cwd" to cwd, "query" to query.trim(), "refMode" to if (exact) "exact" else null, "limit" to limit)

internal suspend fun Daemon.branchSuggestions(
    cwd: String, query: String, exact: Boolean = false, limit: Int = 40,
): Json = rpc("branch_suggestions_request", branchSuggestionFields(cwd, query, exact, limit))

internal suspend fun Daemon.refreshGit(cwd: String) {
    val result = rpc("checkout.refresh.request", json("cwd" to cwd))
    check(result.optBoolean("success")) { ui("Git 操作失败") }
}

internal suspend fun Daemon.listGitStashes(cwd: String): List<GitStash> =
    rpc("stash_list_request", json("cwd" to cwd, "paseoOnly" to false)).gitStashes()

internal data class GitHistoryEntry(
    val sha: String,
    val shortSha: String,
    val subject: String,
    val author: String,
    val files: List<Json>,
)

internal fun Json.gitHistory() = rows("commits").map { entry ->
    GitHistoryEntry(
        entry.str("sha"), entry.str("shortSha"), entry.str("subject"),
        entry.str("authorName"), entry.rows("files"),
    )
}

internal suspend fun Daemon.gitHistory(cwd: String) =
    rpc("checkout.commits.list.request", json("cwd" to cwd)).gitHistory()

internal suspend fun Daemon.commitDiff(cwd: String, sha: String, path: String): List<Json> {
    val result = rpc("checkout.commits.file_diff.request", json("cwd" to cwd, "sha" to sha, "path" to path))
    return listOfNotNull(result.optJSONObject("file"))
}

internal data class PullRequestStatus(val status: Json?, val enabled: Boolean, val authState: String)

internal fun Json.pullRequestStatus() =
    PullRequestStatus(optJSONObject("status"), optBoolean("githubFeaturesEnabled"), str("authState"))

internal suspend fun Daemon.pullRequestStatus(cwd: String) =
    rpc("checkout_pr_status_request", json("cwd" to cwd)).pullRequestStatus()

internal data class PrTimeline(val items: List<Json>, val truncated: Boolean)

internal suspend fun Daemon.pullRequestTimeline(args: Json): PrTimeline {
    val result = rpc("pull_request_timeline_request", args)
    return PrTimeline(result.rows("items"), result.optBoolean("truncated"))
}

internal class PrCheckDetails(val details: Json?)

internal suspend fun Daemon.pullRequestCheck(request: Pair<String, Json>): PrCheckDetails =
    PrCheckDetails(rpc(request.first, request.second).optJSONObject("details"))

internal suspend fun Daemon.subscribeWorkspaceDiff(cwd: String) =
    rpc("subscribe_checkout_diff_request", json("cwd" to cwd, "compare" to reviewCompare("uncommitted", null)))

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

// Keep validation adjacent to the destructive write, after the caller has verified
// the active workspace and re-read both the diff and any opaque file revisions.
internal suspend fun Daemon.discardReviewedFile(
    info: Json, key: ReviewKey, file: Json, snapshot: Json,
    expected: Map<String, DiscardVersion>, actual: Map<String, DiscardVersion>,
) {
    val fields = verifiedDiscard(info, key, file, snapshot, expected, actual)
    val result = rpc("checkout.discard_changes.request", fields, 180000)
    check(result.optBoolean("success")) { ui("主机未能放弃改动") }
}
