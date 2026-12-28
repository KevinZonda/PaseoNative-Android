package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.git.GitCommitDraft
import com.kevinzonda.paseo.feature.git.PrDraft
import com.kevinzonda.paseo.feature.git.reviewWriteAllowed
import com.kevinzonda.paseo.feature.workspace.localBranch
import com.kevinzonda.paseo.feature.workspace.workspaceAccess
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GitWrite(
    val type: String,
    val args: Json = Json(),
    val stashes: List<GitStash>? = null,
    val pr: Json? = null,
    val commit: GitCommit? = null,
    val creating: PrDraft? = null,
) {
    companion object {
        fun commit(files: List<Json>, draft: GitCommitDraft) = GitWrite(
            "checkout_commit_request", json("message" to draft.message.trim(), "addAll" to true),
            commit = GitCommit(files, draft),
        )

        fun pull() = GitWrite("checkout_pull_request")
        fun push() = GitWrite("checkout_push_request")
        fun rename(branch: String) = GitWrite("checkout.rename_branch.request", json("branch" to branch.trim()))
        fun switch(branch: String) = GitWrite("checkout_switch_branch_request", json("branch" to branch))
        fun stash(branch: String) = GitWrite("stash_save_request", json("branch" to branch))
        fun restore(stash: GitStash, stashes: List<GitStash>) =
            GitWrite("stash_pop_request", json("stashIndex" to stash.index), stashes)

        fun createPr(draft: PrDraft) = GitWrite(
            "checkout_pr_create_request",
            json(
                "title" to draft.title,
                "body" to draft.body.ifBlank { null },
                "baseRef" to draft.base.trim().ifBlank { null },
            ),
            creating = draft,
        )
    }
}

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
            val latest = client.checkoutStatus(cwd)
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
                check(it == client.listGitStashes(cwd)) { changed }
            }
            write.pr?.let {
                val result = client.pullRequestStatus(cwd)
                check(result.enabled && result.status != null &&
                    write.matchesPr(result.status, latest, info.obj("features"))) { changed }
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
