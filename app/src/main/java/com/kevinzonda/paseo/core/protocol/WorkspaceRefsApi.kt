package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal suspend fun Daemon.validateBranch(cwd: String, name: String): Json =
    rpc("validate_branch_request", json("cwd" to cwd, "branchName" to name.trim()))

internal fun Json.requireExistingBranch(name: String) {
    check(optBoolean("exists") && str("resolvedRef").isNotBlank()) { ui("分支 {0} 不存在", name) }
}

internal fun Json.requireUnusedLocalBranch(name: String) {
    check(!optBoolean("exists") || optBoolean("isRemote") || str("resolvedRef") != name) {
        ui("本地分支 {0} 已存在", name)
    }
}

internal suspend fun Daemon.worktrees(root: String) =
    rpc("checkout.worktrees.list.request", json("cwd" to root))

internal fun localBranch(ref: String): String {
    val name = ref.trim()
    return if (name.startsWith("refs/remotes/"))
        name.removePrefix("refs/remotes/").substringAfter('/')
    else name.removePrefix("refs/heads/")
}

internal fun Json.branchOptions(checkout: Boolean): List<String> {
    val refs = rows("branchDetails").flatMap { row ->
        val name = row.str("name")
        buildList {
            if (row.optBoolean("hasRemote")) add("refs/remotes/origin/$name")
            if (row.optBoolean("hasLocal")) add("refs/heads/$name")
            if (isEmpty()) add(name)
        }
    }.ifEmpty { values("branches") }.filter { it.isNotBlank() }
    return if (checkout) refs.map(::localBranch).distinct() else refs
}

internal fun Json.prSummary() = json(
    "number" to getInt("number"),
    "title" to str("title"),
    "headRefName" to str("headRefName"),
    "forge" to str("forge", "github"),
    "projectPath" to str("projectPath").ifBlank { null },
)

internal suspend fun Daemon.searchWorkspaceBranches(cwd: String, query: String, checkout: Boolean) =
    branchSuggestions(cwd, query, limit = 20).branchOptions(checkout)

internal class WorkspacePullRequestSearch(cwd: String, query: String, forge: Boolean) {
    // New forges and older GitHub-only hosts use different request names and search kinds.
    val method = if (forge) "forge.search.request" else "github_search_request"
    val fields = json(
        "cwd" to cwd,
        "query" to query.trim(),
        "limit" to 20,
        "kinds" to JSONArray().put(if (forge) "change_request" else "github-pr"),
    )
}

internal class WorkspacePullRequests(result: Json) {
    val authState = result.str("authState")
    val matches = result.rows("items").filter {
        it.str("kind") in listOf("change_request", "pr") && it.optInt("number") > 0
    }
}

internal suspend fun Daemon.searchWorkspacePullRequests(cwd: String, query: String, forge: Boolean): WorkspacePullRequests {
    val search = WorkspacePullRequestSearch(cwd, query, forge)
    return WorkspacePullRequests(rpc(search.method, search.fields))
}
