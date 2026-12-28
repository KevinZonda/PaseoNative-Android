package com.kevinzonda.paseo.feature.workspace

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.canObserveSetup
import com.kevinzonda.paseo.core.protocol.observeWorkspaceSetup
import com.kevinzonda.paseo.core.protocol.runWorkspaceSetup
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.TaskDockButton
import com.kevinzonda.paseo.navigation.TaskDockSlot
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

private fun setupLabel(status: String) = when (status) {
    "running" -> ui("正在初始化")
    "completed" -> ui("初始化完成")
    "failed" -> ui("初始化失败")
    "blocked" -> ui("初始化待确认")
    else -> ""
}

@Composable
internal fun WorkspaceSetupEntry(m: PaseoModel, workspace: Json) {
    val client = m.daemon ?: return
    if (!workspace.hasWorkspaceSetup() || !m.info.workspaceAllows("workspace.read") || m.rich.refused) return
    key(client, workspace.id) {
        var open by remember { mutableStateOf(false) }
        Line(I.Terminal, ui("工作区初始化"), setupLabel(workspace.str("setupStatus"))) { open = true }
        if (open) WorkspaceSetup(m, client, workspace, null, false) { open = false }
    }
}

@Composable
internal fun WorkspaceSetupDock(
    m: PaseoModel,
    workspace: Json?,
    backdrop: CouiBackdrop,
    draft: Boolean = false,
) {
    val client = m.daemon ?: return
    if (workspace == null || !m.info.workspaceAllows("workspace.read") || m.rich.refused) return
    if (!workspace.hasWorkspaceSetup()) return
    key(client, workspace.id) { WorkspaceSetup(m, client, workspace, backdrop, draft) {} }
}

@Composable
private fun WorkspaceSetup(
    m: PaseoModel,
    client: Daemon,
    workspace: Json,
    backdrop: CouiBackdrop?,
    draft: Boolean,
    dismiss: () -> Unit,
) {
    val id = workspace.id
    val owned = m.info.canObserveSetup()
    val hint = workspace.str("setupStatus")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(backdrop == null) }
    var snapshot by remember { mutableStateOf<Json?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Json?>(null) }

    LaunchedEffect(lifecycle, owned, revision, if (owned) "" else hint) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loading = true
            error = ""
            confirmation = null
            try {
                client.observeWorkspaceSetup(id, owned) {
                    confirmation = null
                    snapshot = it
                    loading = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loading = false
                error = e.message ?: ui("加载失败")
            }
        }
    }

    val status = snapshot?.str("status") ?: if (loading || error.isNotBlank()) hint else ""
    if (backdrop != null) {
        val visible = status in listOf("running", "failed", "blocked")
        TaskDockSlot(status.takeIf { visible }, if (draft) Modifier.padding(start = 18.dp) else Modifier) { state ->
            TaskDockButton(backdrop, m.glass, { open = true }, running = state == "running") {
                Icon(I.Terminal, null, Modifier.size(16.dp), tint = muted)
                Text(setupLabel(state), fontSize = 13.sp, maxLines = 1)
            }
        }
    }
    if (!open) return
    val detail = snapshot?.obj("detail") ?: Json()
    val source = snapshot?.optJSONObject("blockedSource")
    val identity = listOfNotNull(
        source?.let { it.str("forge") + "  " + it.str("headRepository") + " #" + it.str("number") },
        detail.str("branchName"), detail.str("worktreePath", workspace.cwd),
    ).filter { it.isNotBlank() }.joinToString("\n")
    val canStart = !sending && !loading && error.isBlank() && m.info.canRunSetup(snapshot)
    Sheet(ui("工作区初始化"), {
        confirmation = null
        open = false
        dismiss()
    }) {
        if (loading || sending) BusyLine()
        Line(I.Terminal, setupLabel(status).ifBlank { ui("暂无初始化记录") }, identity, unlimitedSubtitle = true)
        val message = error.ifBlank { snapshot?.str("error").orEmpty() }
        if (message.isNotBlank()) Line(I.ErrorOutline, ui("初始化详情"), message, palette.error, unlimitedSubtitle = true)
        if (status == "blocked") {
            Hint(ui("来源尚未受信任，自动化已暂停。请先检查代码和初始化脚本。"), Modifier.padding(horizontal = 17.dp))
            when {
                canStart -> Line(I.PlayCircleOutline, ui("允许运行初始化脚本")) { confirmation = snapshot }
                !m.info.workspaceAllows("workspace.write") ->
                    Hint(ui("主机未授予工作区写入权限"), Modifier.padding(horizontal = 17.dp))
                !m.info.obj("features").optBoolean("workspaceSetupRun") ->
                    Hint(ui("请升级主机以允许运行初始化脚本"), Modifier.padding(horizontal = 17.dp))
            }
        }
        if (!loading && !sending) Line(I.Refresh, ui("刷新")) { revision++ }
        SetupOutput(detail)
    }

    val approved = confirmation
    if (approved != null && approved === snapshot && canStart) {
        Confirm(ui("允许运行初始化脚本？"), identity + "\n\n" +
            ui("这会解除此工作区的自动化限制，并在主机上执行项目代码。仅在你信任来源并已检查脚本后继续。"),
            { confirmation = null }, ui("允许运行"), dangerous = true,
        ) {
            if (sending || m.daemon !== client || m.rich.refused || approved !== snapshot ||
                !m.info.canRunSetup(approved)) return@Confirm
            sending = true
            scope.launch {
                try {
                    client.runWorkspaceSetup(id)
                    revision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: ui("初始化失败")
                } finally {
                    sending = false
                }
            }
        }
    }
}

private fun commandStatus(status: String) = when (status) {
    "running" -> ui("运行中")
    "completed" -> ui("已完成")
    "failed" -> ui("失败")
    else -> status
}

@Composable
private fun SetupOutput(detail: Json) {
    val commands = detail.rows("commands")
    val output = detail.str("log").ifBlank { commands.joinToString("\n") { it.str("log") }.trim() }
    SelectionContainer {
        Column(Modifier.padding(horizontal = 17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (command in commands) {
                val code = if (command.isNull("exitCode")) "" else "  " + ui("退出码 {0}", command.str("exitCode"))
                Hint(command.str("index") + "  " + commandStatus(command.str("status")) + code)
                Text(command.str("command"), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Hint(command.str("cwd"))
            }
            if (detail.optBoolean("truncated") || output.length > 32000) Hint(ui("仅显示部分日志"))
            if (output.isNotBlank()) Text(output.takeLast(32000), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}
