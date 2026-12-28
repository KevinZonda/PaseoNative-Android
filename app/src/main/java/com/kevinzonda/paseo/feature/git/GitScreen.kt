package com.kevinzonda.paseo.feature.git

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.WorkspaceBaseEntry
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.navigation.NavigationDetails
import com.kevinzonda.paseo.navigation.navigationRow
import com.kevinzonda.paseo.ui.Request
import com.kevinzonda.paseo.ui.Screen

@Composable
fun GitScreen(m: PaseoModel) {
    val cwd = m.space?.cwd ?: m.agent?.cwd ?: return
    key(m.daemon, m.workspaceId, cwd) { GitDetails(m, cwd) }
}

internal class PrDraft {
    var title by mutableStateOf("")
    var body by mutableStateOf("")
    var base by mutableStateOf("")

    fun clear() {
        title = ""
        body = ""
        base = ""
    }
}

@Composable
private fun GitDetails(m: PaseoModel, cwd: String) {
    var refresh by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, cwd)
    val busy = owner in m.explorer.gitWrites
    var fileDiff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    Screen(m, ui("Git 与改动"), buttons = {
        if (refreshing) Spinner(Modifier.size(22.dp), strokeWidth = 2.dp)
        else Action(I.Refresh, ui("刷新")) {
            val client = m.daemon
            if (client == null || !m.info.obj("features").optBoolean("checkoutRefresh")) refresh++
            else {
                refreshing = true
                m.act {
                    try {
                        client.refreshGit(cwd)
                        refresh++
                    } finally {
                        refreshing = false
                    }
                }
            }
        }
    }) {
        Request(
            m,
            cwd,
            refresh,
            busy,
            m.space?.str("baseBranch"),
            m.space?.str("branch"),
            load = { it.checkoutStatus(cwd) },
        ) { status ->
            if (!status.optBoolean("isGit")) {
                Empty(I.Folder, ui("当前目录不是 Git 仓库"))
                return@Request
            }
            val drafts = m.explorer.gitDraft(owner, status.str("currentBranch"))
            val submit: (GitWrite) -> Unit = { write ->
                m.writeGit(owner, status, write, drafts) { refresh++ }
            }
            Panel(Modifier.padding(horizontal = 14.dp)) {
                Line(
                    I.AccountTree,
                    status.str("currentBranch", "Detached HEAD"),
                    status.str("upstreamRef", cwd),
                    end = { Tag(if (status.optBoolean("isDirty")) ui("有改动") else ui("干净")) },
                )
                GitActions(m, cwd, status, busy, drafts.commit, submit)
            }
            if (busy) BusyLine(Modifier.fillMaxWidth())
            SelectRow(ui("对比"), listOf(ui("本地"), ui("基线"), ui("历史"), "PR"), tab) { tab = it }
            if (tab == 3) {
                PullRequest(m, cwd, refresh, status, drafts.pr, busy, submit)
                return@Request
            }
            val mode = if (tab == 1) "base" else "uncommitted"
            val baseRef = if (tab == 1) status.reviewBaseRef() else null
            if (tab == 1) {
                m.space?.let { work ->
                    WorkspaceBaseEntry(m, work, busy || refreshing, status) { refresh++ }
                }
                if (status.has("comparisonBaseRef") && baseRef == null) {
                    Empty(I.AccountTree, ui("无法对比，请选择有效的基准分支"))
                    return@Request
                }
            }
            if (tab == 2) {
                Request(m, cwd, refresh, load = { it.gitHistory(cwd) }) { commits ->
                    CommitHistory(commits) { sha, path -> fileDiff = sha to path }
                }
                return@Request
            }
            Request(
                m, cwd, tab, baseRef, refresh,
                load = { it.readReviewDiff(cwd, mode, m.info, baseRef) },
            ) { result ->
                if (result.optBoolean("diffTooLarge"))
                    Empty(I.ErrorOutline, ui("改动过大，主机无法返回完整差异"))
                else
                    ReviewFiles(m, cwd, mode, remember(result) { result.rows("files") }, baseRef = baseRef) {
                        refresh++
                    }
            }
        }
    }
    fileDiff?.let { (sha, path) ->
        PaseoSheet({ fileDiff = null }, sha.take(8)) {
            Request(m, cwd, sha, path, load = { it.commitDiff(cwd, sha, path) }) { files ->
                if (files.isEmpty()) Empty(I.Description, ui("没有文本差异"), path)
                else ReviewFiles(m, cwd, "commit:$sha", files, readOnly = true) {}
            }
        }
    }
}

@Composable
private fun CommitHistory(commits: List<GitHistoryEntry>, open: (String, String) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (commits.isEmpty()) item { Empty(I.History, ui("没有提交记录")) }
        items(commits, key = { it.sha }) { commit ->
            var expanded by remember(commit) { mutableStateOf(false) }
            Panel(Modifier.navigationRow(this)) {
                Line(I.Commit, commit.subject, commit.shortSha + "  " + commit.author) {
                    expanded = !expanded
                }
                NavigationDetails(expanded) {
                    commit.files.forEach { file ->
                        val path = file.str("path")
                        Line(I.Description, path, gitLineCounts(file)) { open(commit.sha, path) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PullRequest(
    m: PaseoModel,
    cwd: String,
    version: Int,
    checkout: Json,
    draft: PrDraft,
    busy: Boolean,
    submit: (GitWrite) -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    Request(m, cwd, version, load = { it.pullRequestStatus(cwd) }) { p ->
        val status = p.status
        Form {
            if (status != null) {
                PrDetails(m, cwd, checkout, status, p.enabled && !busy, submit)
            } else if (p.enabled && !m.info.reviewWriteAllowed()) {
                Empty(I.Merge, ui("当前连接仅可查看改动"))
            } else if (p.enabled) {
                Section(ui("创建拉取请求"))
                Field(draft.title, ui("标题")) { draft.title = it }
                Field(draft.base, ui("目标分支（可选）"), Modifier.padding(vertical = 12.dp)) { draft.base = it }
                Field(draft.body, ui("说明"), multi = true) { draft.body = it }
                Cta(
                    if (busy) ui("正在创建…") else ui("创建 PR"),
                    !busy && draft.title.isNotBlank(),
                    Modifier.padding(top = 12.dp),
                ) {
                    confirm = true
                }
            } else Empty(I.Merge, ui("主机尚未启用拉取请求"), p.authState.ifBlank { ui("请检查远程仓库和主机授权") })
        }
    }
    if (confirm)
        Confirm(ui("发布拉取请求？"), ui("主机可能会推送当前分支并在远程仓库创建 PR。\n{0}", draft.title), { confirm = false }, ui("发布")) {
            submit(GitWrite.createPr(draft.title, draft.body, draft.base))
        }
}
