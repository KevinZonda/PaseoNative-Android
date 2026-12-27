package com.kevinzonda.paseo

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

/** A workspace's project menu and the full list (including projects without a workspace). */
@Composable
internal fun ProjectActions(m: PaseoModel, project: Json? = null, selected: ((Json) -> Unit)? = null) {
    val c = m.daemon ?: return
    val access = ProjectAccess(m.info)
    if (m.rich.refused) return
    if (!access.manage) {
        if (access.suggestions) key(c) {
            var viewing by remember { mutableStateOf(false) }
            Line(I.History, ui("最近会话中的项目")) { viewing = true }
            if (viewing) Sheet(ui("最近会话中的项目"), { viewing = false }) {
                ProjectSuggestions(m, c, m.spaces) {}
            }
        }
        return
    }
    if ((project != null && project.str("projectId").isBlank()) || (project == null && !access.list)) return
    key(c, project?.str("projectId")) {
        var open by remember { mutableStateOf(false) }
        var target by remember { mutableStateOf<Json?>(null) }
        val close = { open = false; target = null }
        DisposableEffect(Unit) { onDispose { open = false } }
        val label = if (project == null && access.suggestions) ui("管理项目与建议") else ui("管理项目")
        Line(I.Folder, label, project?.str("projectDisplayName").orEmpty()) { open = true }
        if (open) {
            val current = project ?: target
            if (current != null) {
                val live = m.spaces.firstOrNull { it.str("projectId") == current.str("projectId") } ?: current
                ProjectEditor(m, c, live) { if (project == null) target = null else close() }
            } else {
                Sheet(label, close) {
                    Request(m, c, c.projects.revision, load = { it.rpc("project.list.request") }) { data ->
                        val projects = data.rows("projects")
                        if (projects.isEmpty()) Hint(ui("暂无项目"))
                        projects.forEach { row ->
                            Line(I.Folder, row.str("projectDisplayName"), row.str("projectRootPath")) { target = row }
                        }
                        if (access.suggestions) {
                            Section(ui("最近会话中的项目"))
                            val draftId = m.tabs.draft?.id
                            ProjectSuggestions(m, c, projects) { added ->
                                if (open && target == null && draftId == m.tabs.draft?.id && !m.tabs.submitting &&
                                    m.page == Page.NewChat) {
                                    close()
                                    selected?.invoke(added)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectSuggestions(m: PaseoModel, c: Daemon, projects: List<Json>, selected: (Json) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var candidate by remember { mutableStateOf<Json?>(null) }
    Request(m, c, load = { it.rpc("project.suggestions.request", json("limit" to 30)) }) { response ->
        val rows = projectSuggestions(response, projects)
        if (rows.isEmpty()) Hint(ui("暂无新项目建议"))
        if (adding) BusyLine()
        else rows.forEach { row ->
            val title = row.str("displayName", row.str("rootPath"))
            val sources = row.values("providerIds").joinToString(", ")
            val add = ProjectAccess(m.info).add
            Line(if (add) I.Add else I.Folder, title, row.str("rootPath") + "\n" + sources + " · " +
                ui("{0} 个会话", displayCount(row.optInt("sessionCount"))), unlimitedSubtitle = true,
                click = if (add) ({ candidate = row }) else null)
        }
        response.rows("providerErrors").forEach {
            Line(I.ErrorOutline, it.str("provider"), it.str("message"), palette.error)
        }
    }
    candidate?.let { row ->
        val path = row.str("rootPath")
        Confirm(ui("添加此项目？"), c.host.name + "\n" + path, { candidate = null }, ui("添加")) {
            if (m.daemon !== c || adding || m.rich.refused || !ProjectAccess(m.info).add) return@Confirm
            adding = true
            m.act {
                try {
                    val added = c.rpc("project.add.request", json("cwd" to path)).getJSONObject("project")
                    check(added.str("projectId").isNotBlank() && added.str("projectRootPath").isNotBlank()) {
                        ui("主机未确认项目变更")
                    }
                    c.projects.changed(json("kind" to "upsert", "project" to added))
                    if (m.daemon === c) selected(added)
                    m.refresh(c)
                } finally {
                    adding = false
                }
            }
        }
    }
}

// Decode a bounded preview with Android's orientation handling, strip metadata and pad to square.
private suspend fun readProjectIcon(resolver: ContentResolver, uri: Uri) = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { ui("无法读取图片") }
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val size = info.size
        val edge = maxOf(size.width, size.height)
        if (edge > 256) decoder.setTargetSize(
            (size.width * 256L / edge).toInt().coerceAtLeast(1),
            (size.height * 256L / edge).toInt().coerceAtLeast(1),
        )
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val side = maxOf(bitmap.width, bitmap.height)
    val icon = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    Canvas(icon).drawBitmap(bitmap, (side - bitmap.width) / 2f, (side - bitmap.height) / 2f, null)
    ByteArrayOutputStream().use {
        check(icon.compress(Bitmap.CompressFormat.PNG, 100, it)) { ui("无法读取图片") }
        it.toByteArray()
    }
}

@Composable
private fun ProjectEditor(m: PaseoModel, c: Daemon, project: Json, close: () -> Unit) {
    val id = project.str("projectId")
    val name = project.str("projectDisplayName", id)
    val access = ProjectAccess(m.info)
    val resolver = LocalContext.current.contentResolver
    var busy by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var removal by remember { mutableStateOf<ProjectRemoval?>(null) }
    val clear = { prompt = "" }

    fun submit(action: suspend () -> Unit) {
        if (busy || m.daemon !== c || m.rich.refused) return
        error = ""
        busy = true
        m.act {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: ui("请求失败")
                if (m.daemon === c) m.report(e)
            } finally {
                busy = false
            }
        }
    }

    fun mutate(type: String, fields: suspend () -> Json) = submit {
        val body = fields()
        val allowed = ProjectAccess(m.info)
        check(c === m.daemon && !m.rich.refused && allowed.manage &&
            (type != "project.icon.set.request" || allowed.icon)) { ui("当前主机或工作区已变更") }
        c.rpc(type, body).requireProjectAccepted(id)
        c.projects.changed(json("kind" to "upsert", "projectId" to id))
        if (m.daemon === c) close()
        m.refresh(c)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) mutate("project.icon.set.request") { projectIconFields(id, readProjectIcon(resolver, uri)) }
    }
    val risk = removal
    if (risk != null) {
        ProjectRemovalSheet(m, c, project, risk, busy, { removal = null }) {
            submit {
                removal = null
                val blocked = m.removeProject(c, project, risk)
                if (m.daemon === c) {
                    if (blocked == null) close() else removal = blocked
                }
            }
        }
        return
    }

    Sheet(name, close) {
        Hint(c.host.name + " · " + project.str("projectRootPath"), Modifier.padding(horizontal = 17.dp))
        if (error.isNotBlank()) Line(I.ErrorOutline, ui("请求失败"), error, palette.error, unlimitedSubtitle = true)
        if (busy) {
            BusyLine()
            return@Sheet
        }
        Line(I.Edit, ui("重命名项目")) { prompt = "rename" }
        if (project.str("projectCustomName").isNotBlank())
            Line(I.Refresh, ui("恢复默认项目名")) {
                mutate("project.rename.request") { projectRenameFields(id, "") }
            }
        if (access.icon) {
            Line(I.Image, ui("上传项目图标"), ui("选中的图片会缩放为方形并上传到主机")) { picker.launch("image/*") }
            if (project.str("projectCustomIconRevision").isNotBlank())
                Line(I.DeleteOutline, ui("移除自定义图标")) { prompt = "resetIcon" }
        }
        if (access.remove) Line(I.DeleteOutline, ui("移除项目"), color = palette.error) {
            removal = ProjectRemoval(projectWorkspacePaths(m.spaces, id))
        }
    }
    when (prompt) {
        "rename" -> Prompt(ui("重命名项目"), name, close = clear) {
            mutate("project.rename.request") { projectRenameFields(id, it) }
        }
        "resetIcon" -> Confirm(ui("移除自定义图标？"), name, clear, ui("移除"), dangerous = true) {
            mutate("project.icon.set.request") { projectIconFields(id, null) }
        }
    }
}

@Composable
private fun ProjectRemovalSheet(
    m: PaseoModel, c: Daemon, project: Json, risk: ProjectRemoval, busy: Boolean,
    close: () -> Unit, submit: () -> Unit,
) {
    val guard = navigationGuard(m)
    val name = project.str("projectDisplayName")
    var confirm by remember { mutableStateOf(false) }
    val action = if (risk.warnings.isEmpty()) ui("移除项目") else ui("接受风险并强制移除项目")
    Sheet(action, close) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(c.host.name + " · " + name)
            Hint(project.str("projectRootPath"))
            Text(ui("将归档此项目下的全部工作区和会话，停止任务，并移除项目记录。主机可能运行清理脚本并永久删除托管的工作树或目录。"), color = palette.error)
            val affected = m.agents.filter { it.str("workspaceId") in risk.workspaces }
            val running = risk.workspaces.keys.sumOf { workspaceRunningTasks(it, affected).size }
            Text(ui("当前会话 {0} · 运行中 {1}", displayCount(affected.size), displayCount(running)))
            val pending = affected.count { m.hasPendingFiles(it.id) }
            if (pending > 0) Text(ui("{0} 个会话的待发附件会被移除。", displayCount(pending)), color = palette.error)
            risk.workspaces.forEach { (id, path) ->
                Text(path.ifBlank { id })
                risk.warnings[id]?.warnings?.forEach { Text(it, color = palette.error) }
            }
            Line(I.DeleteOutline, action, color = palette.error) { if (!busy) confirm = true }
            Line(I.Close, ui("取消"), click = close)
        }
    }
    if (confirm) Confirm(action, name + "\n" + project.str("projectRootPath"), { confirm = false },
        action, dangerous = true) { guard(submit) }
}
