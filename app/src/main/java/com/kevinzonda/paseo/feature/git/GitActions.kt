package com.kevinzonda.paseo.feature.git

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.delay

private data class PendingGit(val title: String, val detail: String, val write: GitWrite)

// The workspace write lock remounts the entire checkout view during verification.
internal class GitCommitDraft {
    var branch by mutableStateOf<String?>(null)
    var message by mutableStateOf("")
    var changed by mutableStateOf(false)

    fun clear() {
        branch = null
        message = ""
        changed = false
    }
}

@Composable
private fun CommitSheet(
    m: PaseoModel,
    cwd: String,
    branch: String,
    draft: GitCommitDraft,
    submit: (GitWrite) -> Unit,
) {
    Sheet(ui("暂存并提交全部改动"), { draft.branch = null }) {
        Line(I.AccountTree, branch, cwd, unlimitedSubtitle = true)
        if (draft.changed)
            Text(ui("改动已变化，请核对文件后重新提交。"), Modifier.padding(horizontal = 16.dp), color = palette.error)
        Request(m, cwd, branch, load = { it.readReviewDiff(cwd, "uncommitted", m.info) }) { diff ->
            val files = remember(diff) { diff.commitFiles() }
            when {
                diff.optBoolean("diffTooLarge") -> Empty(I.ErrorOutline, ui("改动过大，主机无法返回完整差异"))
                files == null -> Empty(I.ErrorOutline, diff.problem() ?: ui("当前主机未返回文件列表"))
                files.isEmpty() -> Empty(I.DoneAll, ui("没有改动"))
                else -> {
                    PanelSection(ui("已更改 {0} 个文件", displayCount(files.size)))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                        items(files, key = { it.str("path") }) { file ->
                            val path = file.str("path")
                            val old = file.str("oldPath")
                            Text(if (old.isBlank()) path else "$old → $path",
                                Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        }
                    }
                    Field(draft.message, ui("提交说明"), Modifier.padding(12.dp), multi = true) { draft.message = it }
                    Cta(ui("提交"), draft.message.isNotBlank(), Modifier.padding(12.dp)) {
                        submit(GitWrite.commit(files, draft.message))
                    }
                }
            }
        }
    }
}

@Composable
internal fun GitActions(
    m: PaseoModel,
    cwd: String,
    status: Json,
    busy: Boolean,
    commitDraft: GitCommitDraft,
    submit: (GitWrite) -> Unit,
) {
    val current = status.str("currentBranch")
    val branch = current.ifBlank { "Detached HEAD" }
    val dirty = status.optBoolean("isDirty")
    val writable = m.info.reviewWriteAllowed() && !busy
    var page by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<PendingGit?>(null) }
    val close = { page = "" }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        listOf("commit" to ui("提交"), "pull" to ui("拉取"), "push" to ui("推送")).forEach { (op, title) ->
            val remote = status.gitRemote(op)
            LinkButton(
                onClick = {
                    if (op == "commit") {
                        commitDraft.branch = current
                    }
                    else pending = PendingGit(
                        if (op == "pull") ui("拉取远端更新？") else ui("推送当前分支？"),
                        (if (op == "pull") "$remote → $branch" else "$branch → $remote"),
                        if (op == "pull") GitWrite.pull() else GitWrite.push(),
                    )
                },
                enabled = writable && if (op == "commit") dirty else current.isNotBlank() && remote.isNotBlank(),
            ) { Text(title) }
        }
        Action(I.MoreHoriz, ui("分支与贮藏")) { page = "more" }
    }
    if (writable && commitDraft.branch == current) CommitSheet(m, cwd, branch, commitDraft, submit)
    when (page) {
        "rename" -> Prompt(ui("重命名当前分支"), current, ui("分支名称"), close) {
            if (it.trim().isNotEmpty() && it.trim() != current)
                pending = PendingGit(ui("重命名当前分支"), "$branch → ${it.trim()}",
                    GitWrite.rename(it))
        }
        "switch" -> Sheet(ui("切换分支"), close) {
            var query by remember { mutableStateOf("") }
            SearchField(query, ui("分支名称")) { query = it }
            Request(m, cwd, query, load = {
                delay(280)
                it.branchSuggestions(cwd, query)
            }) { result ->
                val branches = result.branchOptions(true).filter { it != current }
                if (branches.isEmpty()) Empty(I.AccountTree, ui("没有其他分支"))
                branches.forEach { name ->
                    Line(I.AccountTree, name) {
                        pending = PendingGit(ui("切换分支"), "$branch → $name",
                            GitWrite.switch(name))
                    }
                }
            }
        }
        "more" -> Sheet(ui("分支与贮藏"), close) {
            if (!writable) Hint(if (busy) ui("请稍候") else ui("当前连接仅可查看改动"))
            else {
                if (dirty) {
                    Line(I.Archive, ui("贮藏改动"), ui("包括尚未跟踪的文件")) {
                        pending = PendingGit(ui("贮藏改动"), ui("保存并清空工作区改动，包括尚未跟踪的文件。"),
                            GitWrite.stash(branch))
                    }
                    Hint(ui("请先提交或贮藏改动，再切换分支、合并或恢复贮藏。"))
                } else {
                    Line(I.AccountTree, ui("切换分支"), branch) { page = "switch" }
                    val base = status.gitBase()
                    if (base != null) {
                        val direction = "${base.ref} → $branch"
                        Line(I.Merge, ui("从基线合并"), direction) {
                            pending = PendingGit(ui("从基线合并"), direction, base.merge(fromBase = true))
                        }
                        if (base.target != null) {
                            val target = "$branch → ${base.target}"
                            Line(I.Merge, ui("合并到本地基线"), target) {
                                pending = PendingGit(ui("合并到本地基线"), target, base.merge(fromBase = false))
                            }
                            Line(I.Merge, ui("压缩合并到本地基线"), target) {
                                pending = PendingGit(ui("压缩合并到本地基线"), target,
                                    base.merge(fromBase = false, squash = true))
                            }
                        }
                    }
                }
                if (current.isNotBlank())
                    Line(I.AccountTree, ui("重命名当前分支"), current) { page = "rename" }
            }
            PanelSection(ui("贮藏记录"), inset = LineInset)
            Request(m, cwd, load = { it.listGitStashes(cwd) }) { stashes ->
                if (stashes.isEmpty()) Empty(I.Archive, ui("暂无贮藏"))
                stashes.forEach { stash ->
                    val name = "stash@{${stash.index}}  ${stash.message}"
                    Line(I.Unarchive, name, stash.branch, click = if (dirty || !writable) null else ({
                        pending = PendingGit(ui("恢复并移除贮藏？"),
                            ui("将 {0} 应用到 {1}，成功后从贮藏列表移除。", name, branch),
                            GitWrite.restore(stash, stashes))
                    }))
                }
            }
        }
    }
    pending?.let { choice ->
        Confirm(choice.title, "${choice.detail}\n$cwd", { pending = null }) {
            close()
            submit(choice.write)
        }
    }
}
