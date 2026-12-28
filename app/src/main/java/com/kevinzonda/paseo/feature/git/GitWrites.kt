package com.kevinzonda.paseo.feature.git

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.workspace.workspaceAccess
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class GitDrafts {
    val commit = GitCommitDraft()
    val pr = PrDraft()
}

// All Git mutations use the same workspace lock as review discard. RPCs act on
// the current checkout and stash indexes can shift while the dialog is open.
internal fun PaseoModel.writeGit(
    owner: WorkspaceKey,
    status: Json,
    write: GitWrite,
    drafts: GitDrafts,
    refresh: () -> Unit,
) {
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
                if (write.commits) drafts.commit.changed = true
                error(changed)
            }
            if (info.workspaceAccess("read") && (write.switchesBranch || write.renamesBranch)) {
                val branch = write.args.getString("branch")
                val validation = client.validateBranch(cwd, branch)
                if (write.switchesBranch) validation.requireExistingBranch(branch)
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
            if (write.commits) {
                val files = checkNotNull(write.commitFiles)
                check(valid() && drafts.commit.branch == latest.str("currentBranch")) { changed }
                // addAll has no atomic expected-snapshot parameter. Recheck under the
                // workspace lock immediately before sending the mutation.
                val fresh = client.readReviewDiff(cwd, "uncommitted", info)
                if (!withContext(Dispatchers.Default) { fresh.matchesCommit(files) }) {
                    drafts.commit.changed = true
                    return@act
                }
            }
            check(valid()) { changed }
            val result = client.executeGitWrite(cwd, write)
            if (write.commits) drafts.commit.clear()
            if (write.createsPr) drafts.pr.clear()
            if (valid()) error = result.str("url", ui("Git 操作完成"))
        } finally {
            explorer.gitWrites.remove(owner)
            refresh()
        }
    }
}
