package com.kevinzonda.paseo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GitWrite(
    val type: String,
    val args: Json = Json(),
    val stashes: List<GitStash>? = null,
    val pr: Json? = null,
    val commit: GitCommit? = null,
    val creating: PrDraft? = null,
)

internal class GitDrafts {
    val commit = GitCommitDraft()
    val pr = PrDraft()
}

internal class GitCommit(val files: List<Json>, val draft: GitCommitDraft)

internal fun Json.commitFiles(): List<Json>? {
    if (problem() != null || optBoolean("diffTooLarge") || optBoolean("truncated")) return null
    val array = optJSONArray("files") ?: return null
    val paths = mutableSetOf<String>()
    return List(array.length()) { index ->
        val file = array.optJSONObject(index) ?: return null
        val path = file.opt("path") as? String ?: return null
        if (path.isBlank() || !paths.add(path)) return null
        file
    }
}

// Compare only the file records. Request IDs and list order can change between reads.
internal fun Json.matchesCommit(expected: List<Json>): Boolean {
    val files = commitFiles() ?: return false
    if (files.isEmpty() || files.size != expected.size) return false
    val current = files.associateBy { it.str("path") }
    return expected.all { file -> current[file.str("path")]?.toString() == file.toString() }
}

internal data class GitStash(val index: Int, val message: String, val branch: String)

internal fun Json.gitStashes() = rows("entries").mapNotNull {
    val index = it.optInt("index", -1)
    if (index < 0) null else GitStash(index, it.str("message"), it.str("branch"))
}

internal suspend fun Daemon.listGitStashes(cwd: String) =
    rpc("stash_list_request", json("cwd" to cwd, "paseoOnly" to false))

internal data class GitBase(val ref: String, val target: String?) {
    fun merge(fromBase: Boolean, squash: Boolean = false): GitWrite {
        val args = json("baseRef" to ref, "requireCleanTarget" to true)
        if (fromBase) return GitWrite("checkout_merge_from_base_request", args)
        require(target != null)
        return GitWrite("checkout_merge_request", args.put("strategy", if (squash) "squash" else "merge"))
    }
}

internal fun Json.gitBase(): GitBase? {
    val current = str("currentBranch")
    val ref = str("baseRefExact", str("baseRef"))
    if (current.isBlank() || current == "HEAD" || ref.isBlank()) return null
    if (has("baseRefBranch")) {
        val base = optJSONObject("baseRefBranch") ?: return null
        if (base.optBoolean("isCurrent")) return null
        val target = base.str("branch")
        return GitBase(ref, target.takeIf {
            it.isNotBlank() && it != current && base.str("remote") in listOf("", "origin")
        })
    }
    val branch = localBranch(ref.removePrefix("origin/"))
    if (branch == current) return null
    return GitBase(ref, branch.takeUnless {
        ref.startsWith("refs/") && !ref.startsWith("refs/heads/") && !ref.startsWith("refs/remotes/origin/")
    })
}

internal fun Json.sameCheckout(other: Json) = other.optBoolean("isGit") &&
    optBoolean("isDirty") == other.optBoolean("isDirty") &&
    listOf("currentBranch", "repoRoot", "baseRef", "baseRefExact", "upstreamRef", "remoteUrl",
        "pushRemote", "pullRemote").all { str(it) == other.str(it) } && gitBase() == other.gitBase()

internal fun Json.gitRemote(action: String): String {
    val key = action + "Remote"
    return if (has(key)) str(key) else if (optBoolean("hasRemote")) "origin" else ""
}

internal suspend fun Daemon.refreshGit(cwd: String) {
    val result = rpc("checkout.refresh.request", json("cwd" to cwd))
    check(result.optBoolean("success")) { ui("Git 操作失败") }
}

// All Git mutations use the same workspace lock as review discard. RPCs act on
// the current checkout and stash indexes can shift while the dialog is open.
internal fun PaseoModel.writeGit(owner: WorkspaceKey, status: Json, write: GitWrite, refresh: () -> Unit) {
    val client = daemon ?: return
    val cwd = owner.cwd
    if (owner in explorer.gitWrites) return
    fun valid() = daemon === client && client.host.uid == owner.host && workspaceId == owner.workspace &&
        (space?.cwd ?: agent?.cwd) == cwd && info.reviewWriteAllowed()
    explorer.gitWrites[owner] = true
    act {
        try {
            val changed = ui("改动已变化，请刷新后重新确认")
            check(valid()) { changed }
            if (write.pr != null && info.obj("features").optBoolean("checkoutRefresh"))
                client.refreshGit(cwd)
            val latest = client.rpc("checkout_status_request", json("cwd" to cwd))
            if (!status.sameCheckout(latest)) {
                write.commit?.draft?.changed = true
                error(changed)
            }
            if (info.workspaceAccess("read") &&
                write.type in listOf("checkout_switch_branch_request", "checkout.rename_branch.request")
            ) {
                val branch = write.args.getString("branch")
                val validation = client.validateBranch(cwd, branch)
                if (write.type == "checkout_switch_branch_request") validation.requireExistingBranch(branch)
                else validation.requireUnusedLocalBranch(branch)
            }
            write.stashes?.let {
                check(it == client.listGitStashes(cwd).gitStashes()) { changed }
            }
            write.pr?.let {
                val result = client.rpc("checkout_pr_status_request", json("cwd" to cwd))
                check(result.optBoolean("githubFeaturesEnabled") &&
                    write.matchesPr(result.obj("status"), latest, info.obj("features"))) { changed }
            }
            if (write.type == "checkout_commit_request") {
                val commit = checkNotNull(write.commit)
                check(valid() && commit.draft.branch == latest.str("currentBranch")) { changed }
                // addAll has no atomic expected-snapshot parameter. Recheck under the
                // workspace lock immediately before sending the mutation.
                val fresh = client.readReviewDiff(cwd, "uncommitted", info)
                if (!withContext(Dispatchers.Default) { fresh.matchesCommit(commit.files) }) {
                    commit.draft.changed = true
                    return@act
                }
            }
            check(valid()) { changed }
            val result = client.rpc(write.type, write.args.put("cwd", cwd), 180000)
            check(result.optBoolean("success", write.type == "checkout_pr_create_request")) {
                ui("Git 操作失败")
            }
            write.commit?.draft?.clear()
            write.creating?.clear()
            if (valid()) error = result.str("url", ui("Git 操作完成"))
        } finally {
            explorer.gitWrites.remove(owner)
            refresh()
        }
    }
}
