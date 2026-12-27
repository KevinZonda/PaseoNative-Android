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

internal class PlacementPages(initial: String) {
    private var path by mutableStateOf(listOf(initial))
    val current get() = path.last()
    val nested get() = path.size > 1

    fun open(page: String) {
        if (current != page) path = path + page
    }

    fun modeSelected() {
        // Mode is either the entry point or a child of options.
        if (nested) back() else open("options")
    }

    fun back() {
        if (nested) path = path.dropLast(1)
    }
}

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
    val pages = remember(tab.id, client, initial) { PlacementPages(initial) }
    val picker = pages.current
    var adding by registering
    fun move(id: String = "", target: Json? = null) {
        m.tabs.moveDraft(tab.id, id, target)
        close()
    }
    fun choose(next: Placement) {
        update("placement", t.put("mode", next.name))
        if (next == Placement.Current || next == Placement.Directory) close()
        else pages.modeSelected()
    }
    val custom = p.workspace == null && !p.hasProject && !managed
    val canSelect = client != null && p.canManage
    val canBrowse = canSelect && p.multiple && p.canAdd
    val canCreate = canBrowse && p.features.optBoolean("projectCreateDirectory")
    val formInset = Modifier.padding(horizontal = 16.dp)
    when (picker) {
        "clone" -> if (client != null && m.info.canCloneGithubProject()) key(client, tab.id) {
            var active by remember { mutableStateOf(true) }
            DisposableEffect(Unit) { onDispose { active = false } }
            GithubProjectSheet(m, client, registering, back = pages::back, close = close) { source, parent ->
                fun current() = active && m.daemon === client && m.info.canCloneGithubProject() &&
                    m.tabs.draft?.id == tab.id && m.page == Page.NewChat && !m.tabs.submitting
                check(current()) { ui("当前主机或工作区已变更") }
                val project = client.cloneGithubProject(source, parent)
                if (current()) move(target = project)
            }
        } else LaunchedEffect(Unit) { close() }
        "browse", "create" -> if (client != null && canBrowse) key(client) {
            val preference = "project-folder/" + client.host.uid
            val initialFolder = remember {
                val saved = runCatching { m.storage.load(preference) }.getOrDefault("")
                HostDirectory.parse(if (custom && p.cwd.isNotBlank()) p.cwd else saved)
                    ?: HostDirectory.home
            }
            val known = m.spaces.foregroundSpaces().mapNotNull { w ->
                HostDirectory.parse(w.str("projectRootPath", w.cwd))?.let { it to (w.str("projectKind") == "git") }
            }.toMap()
            HostDirectoryPicker(
                client.host.name, initialFolder, known, canCreate, picker == "create",
                list = client::listHostFolders, suggest = client::suggestHostFolders,
                close = close, back = pages::back,
            ) { folder, name ->
                fun current() = m.daemon === client && m.tabs.draft?.id == tab.id &&
                    m.page == Page.NewChat && !m.tabs.submitting
                check(!adding && current()) { ui("当前主机或工作区已变更") }
                adding = true
                try {
                    val project = client.selectHostProject(folder, name)
                    check(current()) { ui("当前主机或工作区已变更") }
                    runCatching { m.storage.save(preference, project.getString("projectRootPath")) }
                    move(target = project)
                } finally {
                    adding = false
                }
            }
        } else LaunchedEffect(Unit) { close() }
        else -> {
            val title = when (picker) {
                "work" -> ui("选择工作区")
                "project" -> ui("选择项目")
                "trees" -> ui("已有工作树")
                "branch" -> ui("选择分支")
                "pr" -> ui("选择 PR")
                else -> ui("在何处工作")
            }
            val back = if (pages.nested) sheetAction(I.ArrowBack, ui("返回"), pages::back) else null
            PaseoSheet(close, title, scrollable = true, back = back) {
                when (picker) {
                    "options" -> {
                        val name = when {
                            managed -> ui("无项目")
                            mode == Placement.Current && p.workspace != null -> p.workspace.title
                            p.hasProject -> p.project?.str("projectDisplayName", p.projectId) ?: p.projectId
                            else -> ui("使用主机上的目录")
                        }
                        Line(I.FolderOpen, name, when {
                            managed -> ui("由主机分配独立目录")
                            mode == Placement.Current || custom -> p.cwd
                            else -> p.root
                        }) { pages.open("work") }
                        if (!managed && p.hasProject && canSelect && p.choices.any { it != Placement.Managed && it != mode })
                            Line(I.ForkRight, ui("在何处工作"), mode.label) { pages.open("mode") }
                        if (mode == Placement.Existing && mode in p.choices)
                            Line(I.Folder, t.str("treeBranch", ui("选择工作树")), p.path) { pages.open("trees") }
                        if (p.isPr && mode in p.choices)
                            Line(I.Search, if (p.pr.has("number")) "#${p.pr.optInt("number")} ${p.pr.str("title")}"
                                else ui("搜索 PR"), p.pr.str("headRefName")) { pages.open("pr") }
                        when {
                            !p.canManage && mode != Placement.Current -> Hint(ui("需要主机工作区管理权限才能新建工作区"), formInset)
                            mode !in p.choices || (custom && !p.canAdd) -> Hint(ui("当前主机不支持此选项，请重新选择工作区"), formInset)
                            custom && canBrowse -> Line(I.FolderOpen, ui("浏览主机目录")) { pages.open("browse") }
                            mode == Placement.Branch || mode == Placement.Checkout -> {
                                val label = if (p.newBranch) ui("基础分支") else ui("已有分支")
                                Line(I.Search, ui("搜索{0}", label)) { pages.open("branch") }
                                Field(p.base, label, formInset) { update("placement", t.put("base", it)) }
                                WorkspaceBranchHint(client, p.root, p.base, false, formInset)
                            }
                        }
                        if (p.newBranch && mode in p.choices) {
                            Field(p.branch, ui("新分支名称"), formInset.padding(top = 10.dp)) {
                                update("placement", t.put("branch", it))
                            }
                            WorkspaceBranchHint(client, p.root, p.branch, true, formInset)
                        }
                        if (mode in p.choices && (p.newBranch || p.isPr || mode == Placement.Checkout))
                            Hint(ui("将在新工作树中检出，可能执行项目初始化脚本。"), formInset.padding(top = 10.dp))
                        if (!m.info.workspaceAccess("write")) Hint(ui("主机未授予工作区写入权限"), formInset)
                    }
                    "work" -> {
                        if (!m.info.workspaceAccess("write")) Hint(ui("主机未授予工作区写入权限"), formInset)
                        if (canSelect) {
                            if (canBrowse) Line(I.FolderOpen, ui("浏览主机目录"), client.host.name) {
                                pages.open("browse")
                            }
                            if (canCreate) Line(I.CreateNewFolder, ui("新建文件夹")) { pages.open("create") }
                            if (m.info.canCloneGithubProject())
                                Line(I.CloudDownload, ui("克隆仓库"), client.host.name) { pages.open("clone") }
                            if (Placement.Managed in p.choices)
                                Line(I.Add, ui("无项目"), ui("由主机分配独立目录")) {
                                    move(target = json("mode" to Placement.Managed.name))
                                }
                            if (p.multiple && p.features.optBoolean("projectList"))
                                Line(I.Folder, ui("全部项目")) { pages.open("project") }
                        }
                        val spaces = m.spaces.foregroundSpaces().filter { it.str("archivingAt").isBlank() }
                            .sortedByDescending { it.str("activityAt", it.str("updatedAt")) }
                        if (spaces.isNotEmpty()) Section(ui("最近使用"))
                        spaces.forEachIndexed { index, w ->
                            if (index == 5) Section(ui("其他工作区"))
                            Line(I.FolderOpen, w.title, w.cwd) { move(w.id) }
                        }
                    }
                    "project" -> {
                        ProjectActions(m) { move(target = it.projectTarget()) }
                        Request(m, client, client?.projects?.revision, load = { it.rpc("project.list.request") }) { result ->
                            val projects = result.rows("projects")
                            if (projects.isEmpty()) Hint(ui("暂无项目"))
                            projects.forEach { project ->
                                Line(I.Folder, project.str("projectDisplayName"), project.str("projectRootPath")) {
                                    move(target = project.projectTarget())
                                }
                            }
                        }
                    }
                    "mode" -> {
                        p.choices.filter { it != Placement.Managed }.forEach { next ->
                            Line(I.ForkRight, next.label, when (next) {
                                Placement.Current -> p.workspace?.cwd.orEmpty()
                                Placement.Directory -> p.root
                                else -> ""
                            }) { choose(next) }
                        }
                    }
                    "trees" -> {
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
                    "branch", "pr" -> RefSearch(m, p) { field, selection ->
                        update("placement", t.put(field, selection))
                        pages.back()
                    }
                }
            }
        }
    }
}

@Composable
private fun RefSearch(
    m: PaseoModel,
    p: DraftPlacement,
    pick: (String, Any) -> Unit,
) {
    var query by remember { mutableStateOf("") }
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
                        .filter(String::isNotBlank).joinToString("  ")) { pick("pr", pr.prSummary()) }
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
