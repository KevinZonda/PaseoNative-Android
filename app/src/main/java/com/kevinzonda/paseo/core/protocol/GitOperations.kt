package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str

internal data class GitWrite(
    val type: String,
    val args: Json = Json(),
    val stashes: List<GitStash>? = null,
    val pr: Json? = null,
    val commitFiles: List<Json>? = null,
) {
    val commits get() = type == COMMIT
    val createsPr get() = type == CREATE_PR
    val switchesBranch get() = type == SWITCH
    val renamesBranch get() = type == RENAME

    companion object {
        private const val COMMIT = "checkout_commit_request"
        private const val CREATE_PR = "checkout_pr_create_request"
        private const val SWITCH = "checkout_switch_branch_request"
        private const val RENAME = "checkout.rename_branch.request"

        fun commit(files: List<Json>, message: String) = GitWrite(
            COMMIT, json("message" to message.trim(), "addAll" to true),
            commitFiles = files,
        )

        fun pull() = GitWrite("checkout_pull_request")
        fun push() = GitWrite("checkout_push_request")
        fun rename(branch: String) = GitWrite(RENAME, json("branch" to branch.trim()))
        fun switch(branch: String) = GitWrite(SWITCH, json("branch" to branch))
        fun stash(branch: String) = GitWrite("stash_save_request", json("branch" to branch))
        fun restore(stash: GitStash, stashes: List<GitStash>) =
            GitWrite("stash_pop_request", json("stashIndex" to stash.index), stashes)

        fun createPr(title: String, body: String, base: String) = GitWrite(
            CREATE_PR,
            json(
                "title" to title,
                "body" to body.ifBlank { null },
                "baseRef" to base.trim().ifBlank { null },
            ),
        )
    }
}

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
