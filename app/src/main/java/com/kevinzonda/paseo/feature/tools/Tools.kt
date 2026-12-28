package com.kevinzonda.paseo.feature.tools

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.ArchivedWorkspaces
import com.kevinzonda.paseo.feature.chat.DeleteChatDialog
import com.kevinzonda.paseo.feature.chat.ResumeSession
import com.kevinzonda.paseo.feature.host.HostQuota
import com.kevinzonda.paseo.feature.workspace.ProjectScriptsEditor
import com.kevinzonda.paseo.feature.workspace.workspaceAccess
import com.kevinzonda.paseo.ui.Request
import com.kevinzonda.paseo.ui.Screen
import kotlinx.coroutines.*

@Composable
fun Commands(m: PaseoModel) {
    Screen(m, ui("斜杠命令")) {
        Request(
            m,
            m.agentId,
            load = { it.composerCommands(m.agentId).rows("commands") },
        ) { commands ->
            LazyColumn {
                if (commands.isEmpty()) item { Empty(I.Code, ui("暂无命令")) }
                items(commands) { c ->
                    val name = "/" + c.str("name").trimStart('/')
                    Line(I.Code, name, c.str("description")) {
                        m.insertText = "$name "
                        m.back()
                    }
                }
            }
        }
    }
}

@Composable
fun Archive(m: PaseoModel) {
    var q by remember(m.active?.uid) { mutableStateOf("") }
    var section by remember(m.active?.uid) { mutableIntStateOf(0) }
    var selected by remember(m.daemon) { mutableStateOf<Json?>(null) }
    var deleting by remember(m.daemon) { mutableStateOf<Json?>(null) }
    var resuming by remember(m.daemon) { mutableStateOf<Json?>(null) }
    var revision by remember(m.daemon) { mutableIntStateOf(0) }
    Screen(m, ui("已归档")) {
        SelectRow("", listOf(ui("会话"), ui("工作区")), section) { section = it }
        SearchField(q, ui("搜索归档")) { q = it }
        if (section == 1) {
            ArchivedWorkspaces(m, q.trim())
            return@Screen
        }
        Request(
            m,
            q,
            m.daemon,
            revision,
            load = { c ->
                delay(240)
                c.archivedAgents(q)
            },
        ) { rows ->
            LazyColumn {
                if (rows.isEmpty()) item { Empty(I.Archive, ui("暂无归档会话")) }
                items(rows, key = { it.id }) { a ->
                    Line(
                        I.Unarchive, a.title, a.cwd,
                        end = {
                            if (m.info.workspaceAllows("workspace.write")) Row {
                                if (m.info.workspaceAllows("workspace.read") && a.resumableHandle() != null)
                                    Action(I.PlayArrow, ui("恢复并启动")) { resuming = a }
                                Action(I.DeleteOutline, ui("永久删除会话")) { deleting = a }
                            }
                        },
                        click = if (m.info.canRestoreChat()) ({ selected = a }) else null,
                    )
                }
            }
        }
    }
    selected?.let { RestoreAgentDialog(m, it) { selected = null } }
    resuming?.let { ResumeSession(m, it) { resuming = null } }
    deleting?.let { DeleteChatDialog(m, it, { deleting = null }) { revision++ } }
}

@Composable
internal fun RestoreAgentDialog(m: PaseoModel, a: Json, dismiss: () -> Unit) {
    val client = m.daemon ?: return
    val page = m.page
    Confirm(ui("恢复会话？"), "${client.host.name}  ${a.title}", dismiss, ui("恢复")) {
        if (m.daemon !== client || m.page != page) return@Confirm
        if (!m.info.obj("features").optBoolean("unarchiveAgent")) {
            m.error = ui("主机不支持恢复会话")
            return@Confirm
        }
        if (!m.info.canRestoreChat()) {
            m.error = ui("当前账号没有恢复会话的权限")
            return@Confirm
        }
        m.act {
            client.restoreArchivedAgent(a.id)
            if (m.daemon !== client) return@act
            m.refresh(client)
            if (m.daemon !== client || m.page != page) return@act
            m.agents.find { it.id == a.id }?.let { m.open(it) } ?: m.back()
        }
    }
}

@Composable
fun Scripts(m: PaseoModel) {
    key(m.active?.uid, m.workspaceId, m.space?.str("projectRootPath")) {
        WorkspaceScripts(m)
    }
}

@Composable
private fun WorkspaceScripts(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    var script by remember(m.daemon) { mutableStateOf<Json?>(null) }
    var editing by remember { mutableStateOf(false) }
    val root = m.space?.str("projectRootPath").orEmpty()
    if (editing) {
        ProjectScriptsEditor(m, root, { editing = false }) { refresh++ }
        return
    }
    val id = m.workspaceId
    Screen(m, ui("工作区脚本"), buttons = { Action(I.Refresh, ui("刷新")) { refresh++ } }) {
        if (!m.info.workspaceAccess("read")) {
            Hint(ui("主机未授予读取权限"), Modifier.padding(18.dp))
            return@Screen
        }
        if (root.isNotBlank() && !m.space?.str("projectId").isNullOrBlank())
            Line(I.Settings, ui("项目脚本配置"), root) { editing = true }
        Request(
            m,
            id,
            m.daemon,
            refresh,
            load = { it.workspaceScripts(id) },
        ) { rows ->
            LazyColumn {
                if (rows.isEmpty()) item { Empty(I.PlayCircleOutline, ui("此工作区没有脚本")) }
                items(rows) { s ->
                    Line(
                        if (s.str("lifecycle") == "running") I.StopCircle else I.PlayCircleOutline,
                        s.str("scriptName"),
                        s.str("lifecycle"),
                    ) {
                        if (m.info.workspaceAccess("write")) script = s
                        else m.error = ui("主机未授予工作区写入权限")
                    }
                }
            }
        }
    }
    script?.let { s ->
        val running = s.str("lifecycle") == "running"
        val client = m.daemon ?: return@let
        Confirm(if (running) ui("停止脚本？") else ui("在主机运行脚本？"), s.str("scriptName"), { script = null }) {
            m.act {
                if (m.daemon !== client || m.workspaceId != id) return@act
                client.setWorkspaceScriptRunning(id, s.str("scriptName"), running = !running)
                refresh++
            }
        }
    }
}

@Composable
fun Plugins(m: PaseoModel) = PluginGallery(m)

@Composable
fun Usage(m: PaseoModel) {
    val client = m.daemon
    val quotas = client != null && m.info.hostUsageMode() != null
    var refresh by remember(client) { mutableIntStateOf(0) }
    Screen(m, ui("用量"), buttons = {
        if (quotas) Action(I.Refresh, ui("刷新")) { refresh++ }
    }) {
        Form {
            if (client == null) Hint(m.status, Modifier.padding(16.dp))
            else if (quotas) HostQuota(m, client, refresh)
            Section(ui("各会话的最近一轮"))
            val agents = m.agents.filter { it.optJSONObject("lastUsage") != null }
            if (agents.isEmpty()) Empty(I.DataUsage, ui("暂无用量记录"))
            else
                Panel {
                    agents.forEach { a ->
                        val u = a.obj("lastUsage")
                        Line(
                            I.ChatBubbleOutline,
                            a.title,
                            ui(
                                "输入 {0}  输出 {1} tokens",
                                displayCount(u.optLong("inputTokens")),
                                displayCount(u.optLong("outputTokens")),
                            ),
                        ) {
                            m.open(a)
                        }
                    }
                }
        }
    }
}

@Composable
fun Schedules(m: PaseoModel) = key(m.active?.uid, m.daemon) { ScheduleScreen(m) }
