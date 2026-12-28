package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.addProject
import com.kevinzonda.paseo.core.protocol.requireExistingBranch
import com.kevinzonda.paseo.core.protocol.validateBranch
import com.kevinzonda.paseo.core.protocol.worktrees
import com.kevinzonda.paseo.core.storage.Directory
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.util.UUID

internal fun Json.workspaceAccess(permission: String) =
    isNull("permissions") || "workspace.$permission" in values("permissions")

internal enum class Placement(private val source: String) {
    Current("当前工作区"),
    Directory("项目目录"),
    Managed("无项目"),
    Existing("已有工作树"),
    Branch("新建分支"),
    Checkout("检出已有分支"),
    PullRequest("检出 PR"),
    BranchFromPr("从 PR 新建分支");

    val label get() = ui(source)
}

internal fun Json.resetPlacement(workspace: String, target: Json?) = apply {
    listOf("worktree", "branch", "base", "cwd").forEach { remove(it) }
    put("custom", workspace.isBlank())
    put("placement", target)
}

internal fun Json.projectTarget() = json(
    "mode" to Placement.Directory.name,
    "projectId" to getString("projectId"),
    "projectRootPath" to getString("projectRootPath"),
    "projectDisplayName" to str("projectDisplayName"),
    "projectKind" to str("projectKind"),
)

internal class DraftPlacement(val workspace: Json?, data: Json, private val info: Json) {
    val target = data.obj("placement")
    val project = if (target.has("projectId")) target else workspace
    val root = project?.str("projectRootPath").orEmpty()
    val projectId = project?.str("projectId").orEmpty()
    val features = info.obj("features")
    val canManage = info.workspaceAccess("manage") && info.workspaceAccess("read")
    val multiple = features.optBoolean("workspaceMultiplicity")
    val canAdd = features.optBoolean("projectAdd")
    val listTrees = features.optBoolean("checkoutWorktreeList")
    val forge = features.optBoolean("forgeSearch")
    private val refActions = features.optBoolean("worktreeRefActions")
    val mode = Placement.entries.find { it.name == target.str("mode") } ?: when {
        data.optBoolean("worktree") -> Placement.Branch // v0.9 draft
        workspace != null -> Placement.Current
        else -> Placement.Directory
    }
    val path = target.str("path")
    val base = target.optString("base", data.str("base"))
    val branch = target.optString("branch", data.str("branch"))
    val pr = target.obj("pr")
    val hasProject = projectId.isNotEmpty() && root.isNotEmpty()
    val isPr = mode == Placement.PullRequest || mode == Placement.BranchFromPr
    val newBranch = mode == Placement.Branch || mode == Placement.BranchFromPr
    val cwd = when (mode) {
        Placement.Current -> workspace?.cwd.orEmpty()
        Placement.Existing -> path
        Placement.Managed -> ""
        else -> root.ifBlank { data.str("cwd").trim() }
    }

    val choices = buildList {
        if (workspace != null) add(Placement.Current)
        if (!canManage) return@buildList
        if (multiple && (hasProject || workspace == null)) add(Placement.Directory)
        if (features.optBoolean("projectlessWorkspaces")) add(Placement.Managed)
        if (!hasProject || project?.str("projectKind") != "git") return@buildList
        if (multiple && listTrees) add(Placement.Existing)
        add(Placement.Branch)
        if (refActions) add(Placement.Checkout)
        add(Placement.PullRequest)
        if (refActions) add(Placement.BranchFromPr)
    }

    val ready = info.workspaceAccess("write") && mode in choices && when (mode) {
        Placement.Managed -> true
        Placement.Current -> workspace?.str("archivingAt").isNullOrEmpty() && cwd.isNotBlank()
        Placement.Directory -> cwd.isNotBlank() && (hasProject || canAdd)
        Placement.Existing -> path.isNotBlank()
        else -> (!newBranch || branch.isNotBlank()) &&
            (if (isPr) pr.optInt("number") > 0 && (forge || pr.str("forge", "github") == "github")
             else localBranch(base).isNotBlank())
    }

    fun source(addedId: String = ""): Json {
        check(ready) { ui("请检查主机权限和工作区选项") }
        return when (mode) {
            Placement.Current -> error(ui("已有工作区无需创建"))
            Placement.Managed -> json("kind" to "managed_directory")
            Placement.Directory, Placement.Existing -> json(
                "kind" to "directory",
                "path" to cwd,
                "projectId" to projectId.ifBlank { addedId.also { check(it.isNotBlank()) } },
            )
            else -> json(
                "kind" to "worktree",
                "cwd" to root,
                "projectId" to projectId,
                "action" to if (newBranch) "branch-off" else "checkout",
                "branchName" to branch.trim().takeIf { newBranch },
            ).apply {
                if (isPr) {
                    val service = pr.str("forge", "github")
                    put("checkoutSource", json(
                        "kind" to "change_request",
                        "forge" to service,
                        "number" to pr.getInt("number"),
                        "projectPath" to pr.str("projectPath").ifBlank { null },
                    ))
                    if (service == "github") put("githubPrNumber", pr.getInt("number"))
                    put("refName", pr.str("headRefName").ifBlank { null })
                } else if (mode == Placement.Checkout) {
                    put("refName", localBranch(base))
                } else put(if (refActions) "refName" else "baseBranch", base.trim())
            }
        }
    }
}

internal fun localBranch(ref: String): String {
    val name = ref.trim()
    return if (name.startsWith("refs/remotes/"))
        name.removePrefix("refs/remotes/").substringAfter('/')
    else name.removePrefix("refs/heads/")
}

internal fun Json.otherWorktrees() =
    rows("worktrees").filter { !it.optBoolean("containsCwd") && it.str("path").isNotEmpty() }
        .sortedByDescending { it.str("createdAt") }

internal fun DraftPlacement.checkWorktrees(response: Json) {
    if (mode == Placement.Existing)
        check(response.otherWorktrees().any {
            it.str("path") == path && it.str("branchName") == target.str("treeBranch")
        }) { ui("工作树已移除或切换分支，请重新选择") }
    if (mode == Placement.Checkout) {
        val busy = response.rows("worktrees").find { it.str("branchName") == localBranch(base) }
        check(busy == null) { ui("该分支已在 {0} 使用，请选择对应的目录或已有工作树", busy?.str("path")) }
    }
}

internal fun workspaceCreationRequest(tabId: String, title: String, source: Json): Json {
    val body = json("source" to source, "title" to title.ifBlank { null })
    val key = UUID.nameUUIDFromBytes("$tabId/$body".toByteArray())
    return body.put("idempotencyKey", "workspace/$key")
}

internal suspend fun DraftPlacement.resolve(
    c: Daemon,
    tabId: String,
    title: String,
    stillConnected: () -> Boolean,
): Json {
    check(ready && stillConnected()) { ui("请重新检查工作区选项") }
    if (mode == Placement.Current) return checkNotNull(workspace)
    // New branches may already exist after an interrupted idempotent create.
    // Only checkout requires the named branch to exist before creation.
    if (mode == Placement.Checkout) {
        val name = localBranch(base)
        c.validateBranch(root, name).requireExistingBranch(name)
        check(stillConnected()) { ui("连接已更改") }
    }
    if (listTrees && (mode == Placement.Existing || mode == Placement.Checkout))
        checkWorktrees(c.worktrees(root))
    val added = if (mode == Placement.Directory && !hasProject)
        c.addProject(cwd).getString("projectId")
    else ""
    check(stillConnected()) { ui("连接已更改") }
    return c.createWithProgress(
        "workspace.create.request",
        workspaceCreationRequest(tabId, title, source(added)),
        180000,
    ).also {
        check(it.id.isNotBlank() && it.cwd.isNotBlank()) { ui("主机没有返回工作区目录") }
    }
}
