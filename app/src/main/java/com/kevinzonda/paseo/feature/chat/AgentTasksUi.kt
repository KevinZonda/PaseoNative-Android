package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.tools.ScheduleForm
import com.kevinzonda.paseo.feature.tools.cadenceLabel
import com.kevinzonda.paseo.feature.workspace.WorkspaceSetupDock
import com.kevinzonda.paseo.navigation.TaskDockButton
import com.kevinzonda.paseo.navigation.TaskDockSlot
import com.kevinzonda.paseo.navigation.navigationGuard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun localTime(value: String): String = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
}.getOrDefault("")

private val Json.trackTitle get() =
    str("name", str("prompt", str("description", str("command", str("kind", id)))))

@Composable
internal fun AgentTaskTracks(m: PaseoModel, a: Json, backdrop: CouiBackdrop, menu: MutableState<ChatPanel?>) {
    val client = m.daemon ?: return
    fun currentAccess() = TrackAccess(m.info)
    val access = currentAccess()
    key(client, a.id, a.str("workspaceId")) {
        val parent = a.parentOn(m.info.str("serverId"))
        val session = m.agents.find { parent.isNotBlank() && it.id == parent }
        val guard = navigationGuard(m)
        TaskDockSlot(session) {
            TaskChip(I.AccountTree, ui("父会话"), m.glass, backdrop) {
                if (session != null && m.daemon === client && m.agentId == a.id) guard { m.open(session) }
            }
        }
        WorkspaceSetupDock(m, m.space, backdrop)
        fun valid() = m.daemon === client && m.agentId == a.id && m.page == Page.Chat &&
            m.workspaceId == a.str("workspaceId")
        fun manageSchedules() = guard {
            menu.value = null
            m.navigate(Page.Schedules)
        }
        if (access.canListBackgroundWork(a)) TaskTrack(
            client, a, backdrop, menu, m.glass, ::valid, ::currentAccess,
        )
        if (access.schedules) TaskTrack(
            client, a, backdrop, menu, m.glass, ::valid, ::currentAccess,
            manageSchedules = ::manageSchedules,
        )
    }
}

@Composable
private fun TaskChip(icon: ImageVector, label: String, glass: Int, backdrop: CouiBackdrop, open: () -> Unit) {
    TaskDockButton(backdrop, glass, open) {
        Icon(icon, null, Modifier.size(16.dp), tint = muted)
        Text(label, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun TaskTrack(
    client: Daemon,
    a: Json,
    backdrop: CouiBackdrop,
    menu: MutableState<ChatPanel?>,
    glass: Int,
    valid: () -> Boolean,
    currentAccess: () -> TrackAccess,
    manageSchedules: (() -> Unit)? = null,
) {
    val access = currentAccess()
    val heartbeat = manageSchedules != null
    val panel = if (heartbeat) ChatPanel.Heartbeats else ChatPanel.Background
    val icon = if (heartbeat) I.Schedule else I.Terminal
    val summary = a.obj("backgroundWork")
    val id = a.id
    val tracks = client.tracks
    var rows by remember { mutableStateOf(emptyList<Json>()) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val visible = menu.value == panel
    if (!heartbeat) DisposableEffect(tracks, id) {
        tracks.watched = id
        onDispose { if (tracks.watched == id) tracks.clearWork() }
    }
    val signal = if (heartbeat) tracks.heartbeatRevision else 0
    val change = if (heartbeat && !access.live && rows.isNotEmpty()) a.busy else false
    val pushed = if (heartbeat) null else tracks.work
    LaunchedEffect(revision, visible, signal, change, summary.optInt("count", 0)) {
        loading = true
        error = ""
        val before = tracks.work
        try {
            if (heartbeat) {
                rows = client.listHeartbeats(id)
            } else {
                client.listBackgroundTasks(id) { before === tracks.work }?.let { rows = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: ui("任务同步失败")
        } finally {
            loading = false
        }
    }
    LaunchedEffect(pushed) {
        if (pushed != null && pushed.str("agentId") == id) {
            rows = backgroundItems(pushed, id)
            error = ""
        }
    }
    val count = if (rows.isNotEmpty() || (!loading && error.isEmpty())) rows.size
        else if (heartbeat) summary.optInt("heartbeatCount", 0)
        else (summary.optInt("count", 0) - summary.optInt("heartbeatCount", 0)).coerceAtLeast(0)
    val chip = if (count > 0) {
        val next = rows.firstOrNull { it.str("status") == "active" }?.str("nextRunAt").orEmpty()
        val time = if (rows.isNotEmpty() && rows.all { it.str("status") == "paused" }) ui("已暂停")
            else localTime(next)
        if (heartbeat) ui("定时 {0}", count) + if (time.isEmpty() || error.isNotEmpty()) "" else "  $time"
            else ui("后台 {0}", count)
    } else null
    TaskDockSlot(chip) { label ->
        TaskChip(icon, label, glass, backdrop) { if (chip != null) menu.value = panel }
    }
    if (!visible) return
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf<Pair<Json, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val close = { menu.value = null }
    Sheet(if (heartbeat) ui("本会话定时任务") else ui("后台任务"), close) {
        if (manageSchedules != null) Line(I.Schedule, ui("管理全部计划任务"), ui("新建或修改主机上的计划")) {
            manageSchedules()
        }
        if (loading || busy) Spinner(Modifier.padding(16.dp).size(20.dp), strokeWidth = 2.dp)
        else Line(I.Refresh, if (error.isBlank()) ui("刷新") else ui("同步失败，点按重试"), error) { revision++ }
        if (message.isNotEmpty()) Hint(message, Modifier.padding(horizontal = 18.dp))
        if (rows.isEmpty() && !loading && error.isBlank())
            Empty(icon, if (heartbeat) ui("本会话暂无定时任务") else ui("暂无后台任务"))
        rows.forEach { task ->
            val paused = task.str("status") == "paused"
            val detail = if (heartbeat) {
                val timing = ScheduleForm.from(task).cadenceLabel()
                val next = localTime(task.str("nextRunAt"))
                "$timing  " + if (paused) ui("已暂停") else if (next.isEmpty()) ui("已启用") else ui("下次 {0}", next)
            } else listOf(task.str("kind"), localTime(task.str("startedAt"))).filter(String::isNotBlank).joinToString("  ")
            Line(icon, task.trackTitle, detail, end = {
                if (!busy && !loading && error.isEmpty()) Row {
                    if (heartbeat) {
                        Action(I.PlayArrow, ui("运行一次 {0}", task.trackTitle)) { command = task to "run-once" }
                        if (paused) Action(I.PlayCircle, ui("恢复 {0}", task.trackTitle)) { command = task to "resume" }
                        else Action(I.Pause, ui("暂停 {0}", task.trackTitle)) { command = task to "pause" }
                    } else if (task.stoppable(access))
                        Action(I.StopCircle, ui("停止 {0}", task.trackTitle), tint = palette.error) { command = task to "stop" }
                }
            })
            val text = task.str(if (heartbeat) "prompt" else "command")
            if (text.isNotBlank()) SelectionContainer {
                Hint(text, Modifier.padding(start = 51.dp, end = 16.dp, bottom = 10.dp))
            }
        }
    }
    command?.let { (task, op) ->
        val label = when (op) {
            "stop" -> ui("停止后台任务")
            "run-once" -> ui("运行一次")
            "pause" -> ui("暂停计划")
            else -> ui("恢复计划")
        }
        Confirm(ui("{0}？", label), task.trackTitle, { command = null }, label) {
            if (!valid() || busy) return@Confirm
            busy = true
            message = ""
            scope.launch {
                try {
                    if (heartbeat) {
                        client.changeHeartbeat(id, task, op, valid)
                    } else {
                        val current = rows.find { it.id == task.id }
                        check(valid() && current != null && current.stoppable(currentAccess()) &&
                            current.str("stopToken") == task.str("stopToken")) { ui("任务已更改，请刷新后重试") }
                        client.stopBackgroundTask(id, task)
                    }
                    message = ui("{0}，主机已确认", label)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: ui("操作失败")
                } finally {
                    busy = false
                    revision++
                }
            }
        }
    }
}
