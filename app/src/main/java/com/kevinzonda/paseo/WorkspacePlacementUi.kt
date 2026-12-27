package com.kevinzonda.paseo

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray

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

@Composable
internal fun WorkspacePlacementSheet(
    m: PaseoModel,
    tab: WorkspaceTab,
    p: DraftPlacement,
    registering: MutableState<Boolean>,
    initial: String,
    close: () -> Unit,
    update: (String, Any?) -> Unit,
) {
    val t = p.target
    val mode = p.mode
    val managed = mode == Placement.Managed
    val client = m.daemon
    var picker by remember(tab.id) { mutableStateOf(initial) }
    var adding by registering
    fun move(id: String = "", target: Json? = null) {
        m.tabs.moveDraft(tab.id, id, target)
        if (id.isBlank() && target == null) picker = "options" else close()
    }
    fun choose(next: Placement) {
        update("placement", t.put("mode", next.name))
        if (next == Placement.Current || next == Placement.Directory) close()
        else picker = "options"
    }
    val custom = p.workspace == null && !p.hasProject && !managed
    val canSelect = client != null && p.canManage
    if (picker == "options") Sheet(ui("在何处工作"), close) {
        val name = when {
            managed -> ui("无项目")
            mode == Placement.Current && p.workspace != null -> p.workspace.title
            p.hasProject -> p.project?.str("projectDisplayName", p.projectId) ?: p.projectId
            else -> ui("使用主机上的目录")
        }
        Line(I.FolderOpen, name, when {
            managed -> ui("由主机分配独立目录")
            mode == Placement.Current -> p.cwd
            else -> p.root
        }) { picker = "work" }
        if (!managed && p.hasProject && canSelect && p.choices.any { it != Placement.Managed && it != mode })
            Line(I.ForkRight, ui("在何处工作"), mode.label) { picker = "mode" }
        if (mode == Placement.Existing && mode in p.choices)
            Line(I.Folder, t.str("treeBranch", ui("选择工作树")), p.path) { picker = "trees" }
        if (p.isPr && mode in p.choices)
            Line(I.Search, if (p.pr.has("number")) "#${p.pr.optInt("number")} ${p.pr.str("title")}"
                else ui("搜索 PR"), p.pr.str("headRefName")) { picker = "pr" }
        when {
            !p.canManage && mode != Placement.Current -> Hint(ui("需要主机工作区管理权限才能新建工作区"))
            mode !in p.choices || (custom && !p.canAdd) -> Hint(ui("当前主机不支持此选项，请重新选择工作区"))
            custom -> {
                val cwd = tab.fields().optString("cwd")
                Field(cwd, ui("项目绝对路径"), Modifier.padding(top = 10.dp)) { update("cwd", it) }
                Request(m, client, cwd, load = { c ->
                    delay(300)
                    c.rpc("directory_suggestions_request", json(
                        "query" to cwd, "includeDirectories" to true, "includeFiles" to false, "limit" to 5,
                    ))
                }) { result ->
                    result.values("directories").filter { it != cwd }.forEach { path ->
                        Line(I.Folder, path) { update("cwd", path) }
                    }
                }
                if (adding) BusyLine()
                else if (cwd.isNotBlank() && canSelect)
                    Line(I.Add, ui("添加项目并选择工作树"), ui("将此目录登记到主机项目列表")) {
                        if (adding || m.tabs.submitting) return@Line
                        adding = true
                        m.act {
                            try {
                                val project = checkNotNull(client).rpc("project.add.request",
                                    json("cwd" to cwd.trim())).getJSONObject("project")
                                val live = m.tabs.draft?.takeIf { it.id == tab.id }?.fields()
                                if (m.daemon === client && !m.tabs.submitting && live != null &&
                                    live.str("cwd") == cwd && !live.has("placement"))
                                    move(target = project.projectTarget())
                            } finally {
                                adding = false
                            }
                        }
                    }
            }
            mode == Placement.Branch || mode == Placement.Checkout -> {
                val label = if (p.newBranch) ui("基础分支") else ui("已有分支")
                Line(I.Search, ui("搜索{0}", label)) { picker = "branch" }
                Field(p.base, label) { update("placement", t.put("base", it)) }
            }
        }
        if (p.newBranch && mode in p.choices)
            Field(p.branch, ui("新分支名称"), Modifier.padding(top = 10.dp)) {
                update("placement", t.put("branch", it))
            }
        if (mode in p.choices && (p.newBranch || p.isPr || mode == Placement.Checkout))
            Hint(ui("将在新工作树中检出，可能执行项目初始化脚本。"), Modifier.padding(top = 10.dp))
        if (!m.info.workspaceAccess("write")) Hint(ui("主机未授予工作区写入权限"))
    }
    when (picker) {
        "work" -> Sheet(ui("工作区"), close) {
            if (!m.info.workspaceAccess("write")) Hint(ui("主机未授予工作区写入权限"))
            if (canSelect) {
                if (Placement.Managed in p.choices)
                    Line(I.Add, ui("无项目"), ui("由主机分配独立目录")) {
                        move(target = json("mode" to Placement.Managed.name))
                    }
                if (p.multiple && p.canAdd) Line(I.Add, ui("使用其他目录")) { move() }
                if (p.multiple && p.features.optBoolean("projectList"))
                    Line(I.Folder, ui("从主机项目新建")) { picker = "project" }
            }
            m.spaces.filter { it.str("archivingAt").isBlank() }.forEach { w ->
                Line(I.FolderOpen, w.title, w.cwd) { move(w.id) }
            }
        }
        "project" -> Sheet(ui("选择项目"), close) {
            Request(m, client, load = { it.rpc("project.list.request") }) { result ->
                val projects = result.rows("projects")
                if (projects.isEmpty()) Hint(ui("暂无项目"))
                projects.forEach { project ->
                    Line(I.Folder, project.str("projectDisplayName"), project.str("projectRootPath")) {
                        move(target = project.projectTarget())
                    }
                }
            }
        }
        "mode" -> Sheet(ui("在何处工作"), close) {
            p.choices.filter { it != Placement.Managed }.forEach { next ->
                Line(I.ForkRight, next.label, when (next) {
                    Placement.Current -> p.workspace?.cwd.orEmpty()
                    Placement.Directory -> p.root
                    else -> ""
                }) { choose(next) }
            }
        }
        "trees" -> Sheet(ui("已有工作树"), close) {
            Request(m, client, p.root, load = { it.worktrees(p.root) }) { result ->
                val trees = result.otherWorktrees()
                if (trees.isEmpty()) Hint(ui("项目目录外没有其他工作树"))
                trees.forEach { tree ->
                    Line(I.Folder, tree.str("branchName", ui("分离的 HEAD")), tree.str("path")) {
                        update("placement", t.put("path", tree.str("path"))
                            .put("treeBranch", tree.str("branchName")))
                        close()
                    }
                }
            }
        }
        "branch", "pr" -> RefSearch(m, p, close) { field, selection ->
            update("placement", t.put(field, selection))
            picker = "options"
        }
    }
}

@Composable
private fun RefSearch(
    m: PaseoModel,
    p: DraftPlacement,
    close: () -> Unit,
    pick: (String, Any) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    Sheet(if (p.isPr) ui("选择 PR") else ui("选择分支"), close) {
        SearchField(query, if (p.isPr) ui("编号或标题") else ui("分支名称")) { query = it }
        Request(m, m.daemon, p.root, query, p.forge, load = { c ->
            delay(280)
            val args = json("cwd" to p.root, "query" to query.trim(), "limit" to 20)
            if (p.isPr) {
                args.put("kinds", JSONArray().put(if (p.forge) "change_request" else "github-pr"))
                c.rpc(if (p.forge) "forge.search.request" else "github_search_request", args)
            } else c.rpc("branch_suggestions_request", args)
        }) { result ->
            if (p.isPr) {
                val prs = result.rows("items").filter {
                    it.str("kind") in listOf("change_request", "pr") && it.optInt("number") > 0
                }
                if (prs.isEmpty()) Hint(when (result.str("authState")) {
                    "cli_missing" -> ui("主机缺少代码托管服务的命令行工具")
                    "unauthenticated" -> ui("请先在主机登录代码托管服务")
                    "no_remote" -> ui("项目没有远程仓库")
                    else -> ui("没有找到 PR")
                })
                prs.forEach { pr ->
                    Line(I.ForkRight, "#${pr.optInt("number")} ${pr.str("title")}",
                        listOf(pr.str("projectPath"), pr.str("headRefName"), pr.str("state"))
                            .filter(String::isNotBlank).joinToString(" · ")) { pick("pr", pr.prSummary()) }
                }
            } else {
                val refs = result.branchOptions(!p.newBranch)
                if (refs.isEmpty()) Hint(ui("没有找到分支"))
                refs.forEach { ref ->
                    Line(I.ForkRight, localBranch(ref), ref.takeIf { it.startsWith("refs/") }.orEmpty()) {
                        pick("base", ref)
                    }
                }
            }
        }
    }
}
