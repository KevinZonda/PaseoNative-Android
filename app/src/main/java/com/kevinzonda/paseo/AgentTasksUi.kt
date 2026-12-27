package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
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

// Keep the last non-empty label while closing. Animate the occupied width, so
// the other controls on the same horizontally scrolling row also move with it.
@Composable
internal fun <T : Any> TaskDockSlot(
    item: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        item != null,
        modifier,
        enter = if (motion) fadeIn(tween(PaseoMotion.Fade)) +
            expandIn(tween(PaseoMotion.Move), expandFrom = Alignment.BottomStart)
        else EnterTransition.None,
        exit = if (motion) fadeOut(tween(PaseoMotion.Fade)) +
            shrinkOut(tween(PaseoMotion.Move), shrinkTowards = Alignment.BottomStart)
        else ExitTransition.None,
    ) {
        var previous by remember { mutableStateOf(item) }
        if (item != null) SideEffect { previous = item }
        (item ?: previous)?.let { content(it) }
    }
}

@Composable
internal fun Modifier.taskLabelSize(): Modifier = if (LocalMotion.current)
    animateContentSize(tween(PaseoMotion.Move), alignment = Alignment.CenterStart)
else this

@Composable
internal fun AgentTaskTracks(m: PaseoModel, a: Json, backdrop: CouiBackdrop, menu: MutableState<String>) {
    val client = m.daemon ?: return
    val access = TrackAccess(m.info)
    key(client, a.id, a.str("workspaceId")) {
        val parent = a.parentOn(m.info.str("serverId"))
        val session = m.agents.find { parent.isNotBlank() && it.id == parent }
        TaskDockSlot(session) {
            TaskChip(I.AccountTree, ui("父会话"), m, backdrop) { if (session != null) m.open(session) }
        }
        if (access.canListBackgroundWork(a)) TaskTrack(m, client, a, access, backdrop, menu, false)
        if (access.schedules) TaskTrack(m, client, a, access, backdrop, menu, true)
    }
}

@Composable
private fun TaskChip(icon: ImageVector, label: String, m: PaseoModel, backdrop: CouiBackdrop, open: () -> Unit) {
    Row(
        Modifier.heightIn(min = 38.dp).glass(backdrop, 22.dp, m.glass).tactile(open)
            .taskLabelSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = muted)
        Text(label, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun TaskTrack(
    m: PaseoModel,
    client: Daemon,
    a: Json,
    access: TrackAccess,
    backdrop: CouiBackdrop,
    menu: MutableState<String>,
    heartbeat: Boolean,
) {
    val name = if (heartbeat) "heartbeats" else "background"
    val icon = if (heartbeat) I.Schedule else I.Terminal
    val summary = a.obj("backgroundWork")
    val id = a.id
    val tracks = client.tracks
    var rows by remember { mutableStateOf(emptyList<Json>()) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val visible = menu.value == name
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
                rows = agentHeartbeats(client.rpc("schedule/list").rows("schedules"), id)
            } else {
                val reply = client.rpc("agent.background_work.list.request", json("agentId" to id))
                if (before === tracks.work) rows = backgroundItems(reply, id)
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
        if (heartbeat) ui("定时 · {0}", count) + if (time.isEmpty() || error.isNotEmpty()) "" else " · $time"
            else ui("后台 · {0}", count)
    } else null
    TaskDockSlot(chip) { label ->
        TaskChip(icon, label, m, backdrop) { if (chip != null) menu.value = name }
    }
    if (!visible) return
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf<Pair<Json, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val close = { menu.value = "" }
    fun valid() = m.daemon === client && m.agentId == id && m.page == Page.Chat &&
        m.workspaceId == a.str("workspaceId")
    Sheet(if (heartbeat) ui("本会话定时任务") else ui("后台任务"), close) {
        if (heartbeat) Line(I.Schedule, ui("管理全部计划任务"), ui("新建或修改主机上的计划")) {
            close()
            m.navigate(Page.Schedules)
        }
        if (loading || busy) Spinner(Modifier.padding(16.dp).size(20.dp), strokeWidth = 2.dp)
        else Line(I.Refresh, if (error.isBlank()) ui("刷新") else ui("同步失败，点按重试"), error) { revision++ }
        if (message.isNotEmpty()) Hint(message, Modifier.padding(horizontal = 18.dp))
        if (rows.isEmpty() && !loading && error.isBlank())
            Empty(icon, if (heartbeat) ui("本会话暂无定时任务") else ui("暂无后台任务"))
        rows.forEach { task ->
            val paused = task.str("status") == "paused"
            val cadence = task.obj("cadence")
            val detail = if (heartbeat) {
                val timing = cadence.str("expression", ui("每 {0} 分钟", cadence.optLong("everyMs") / 60000))
                val next = localTime(task.str("nextRunAt"))
                "$timing · " + if (paused) ui("已暂停") else if (next.isEmpty()) ui("已启用") else ui("下次 {0}", next)
            } else listOf(task.str("kind"), localTime(task.str("startedAt"))).filter(String::isNotBlank).joinToString(" · ")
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
                        val fresh = client.rpc("schedule/inspect", json("scheduleId" to task.id)).obj("schedule")
                        check(valid() && fresh.id == task.id && fresh.str("updatedAt") == task.str("updatedAt") &&
                            agentHeartbeats(listOf(fresh), id).isNotEmpty()) { ui("计划已更改，请刷新后重试") }
                        val reply = client.rpc("schedule/$op", json("scheduleId" to task.id), 3600000)
                        check(reply.obj("schedule").id == task.id) { ui("主机未确认修改") }
                    } else {
                        val current = rows.find { it.id == task.id }
                        check(valid() && current != null && current.stoppable(TrackAccess(m.info)) &&
                            current.str("stopToken") == task.str("stopToken")) { ui("任务已更改，请刷新后重试") }
                        val reply = client.rpc("agent.background_work.stop.request",
                            json("agentId" to id, "itemId" to task.id, "stopToken" to task.str("stopToken")))
                        check(reply.str("agentId") == id && reply.str("itemId") == task.id) { ui("主机未确认停止") }
                    }
                    message = ui("{0} · 主机已确认", label)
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
