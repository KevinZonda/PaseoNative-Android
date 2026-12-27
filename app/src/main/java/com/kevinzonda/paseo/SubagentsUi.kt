package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SubagentDock(
    m: PaseoModel,
    parent: Json,
    backdrop: CouiBackdrop,
    modifier: Modifier = Modifier,
) {
    val state = m.subagents
    val uid = m.active?.uid.orEmpty()
    val client = m.daemon
    val keyboard = LocalSoftwareKeyboardController.current
    val id = parent.id
    val active = m.agentId == id
    if (!active) return

    val launches =
        remember(m.entries) {
            m.entries.filter {
                it.type == "tool_call" &&
                    it.item.optJSONObject("detail")?.str("type") == "sub_agent"
            }
        }
    LaunchedEffect(uid, id, launches) {
        state.bind(uid, id)
        state.observeLaunches(launches)
    }
    LaunchedEffect(uid, client, id, state.revision) {
        state.bind(uid, id)
        if (client != null && TrackAccess(m.info).provider)
            state.loadList(client, id)
    }
    LaunchedEffect(state.visible) { if (state.visible) keyboard?.hide() }
    val children = state.all
    val server = m.info.str("serverId")
    val managed = remember(m.agents, server, id) { m.agents.filter { it.managedChild(server, id) } }
    val running = children.count { it.runningChild } + managed.count { it.busy }
    val failed = children.count { it.str("status") == "failed" } + managed.count { it.str("status") == "error" }
    var flash by remember(uid, id) { mutableStateOf(false) }
    var lastCount by remember(uid, id) { mutableIntStateOf(0) }
    LaunchedEffect(running, client) {
        flash =
            client != null &&
                lastCount > 0 &&
                running == 0 &&
                children.size + managed.size > 0 && managed.all { it.finishedManaged } &&
                children.all { it.str("status") == "completed" }
        lastCount = running
        if (flash) {
            delay(2400)
            flash = false
        }
    }
    val online = client != null
    val signal =
        when {
            !online -> "offline"
            running > 0 -> "running"
            failed > 0 -> "error"
            flash -> "completed"
            else -> "idle"
        }
    val label =
        when (signal) {
            "offline" -> ui("子代理 · 离线")
            "running" -> ui("{0} 个运行中", running)
            "error" -> ui("{0} 个失败", failed)
            "completed" -> ui("已完成")
            else -> ui("子代理 · {0}", children.size + managed.size)
        }
    val maxWidth = (LocalConfiguration.current.screenWidthDp / 2 - 48).coerceAtLeast(96).dp
    val motion = LocalMotion.current
    AnimatedVisibility(
        children.isNotEmpty() || managed.isNotEmpty(),
        modifier = modifier,
        enter = if (motion) fadeIn() + scaleIn(initialScale = .9f) else EnterTransition.None,
        exit = if (motion) fadeOut() else ExitTransition.None,
    ) {
        Row(
            Modifier.widthIn(max = maxWidth)
                .heightIn(min = 38.dp)
                .glass(backdrop, 22.dp, m.glass)
                .runningGlow(22.dp, signal == "running" && motion)
                .tactile { state.showList() }
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    stateDescription = ui("子代理，{0}", label)
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (signal == "completed") Icon(I.CheckCircle, null, Modifier.size(15.dp), tint = green)
            else if (signal == "idle") Icon(I.AccountTree, null, Modifier.size(15.dp), tint = muted)
            else StatusDot(signal, size = 14.dp)
            Text(
                label,
                Modifier.weight(1f, false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    if (state.visible) key(uid, id, client) { SubagentPanel(m, parent, state, children, managed) }
}

@Composable
private fun SubagentPanel(m: PaseoModel, parent: Json, state: Subagents, children: List<Json>, managed: List<Json>) {
    val client = m.daemon
    val selected = state.selected
    val record = state.find(selected)
    PaseoSheet(close = state::dismiss) {
        if (selected.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(ui("子代理"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                if (state.loading)
                    Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                else if (client != null)
                    Action(I.Refresh, ui("刷新子代理"), tint = muted, click = state::refresh)
                Action(I.Close, ui("关闭"), tint = muted, click = state::dismiss)
            }
            if (client == null)
                Hint(ui("离线 · 状态可能已变化"), Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            else if (state.failure)
                Hint(ui("子代理列表同步失败，可点刷新重试"), Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            ChildDirectory(m, parent, children, managed)
        } else
            key(selected) {
                val child = record ?: json("id" to selected, "title" to selected)
                Column(Modifier.fillMaxWidth().fillMaxHeight(.93f)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Action(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            ui("返回子代理列表"),
                            tint = muted,
                            click = state::showList,
                        )
                        ProviderIcon(child.str("provider", parent.str("provider")))
                        Text(
                            child.childTitle,
                            Modifier.weight(1f).padding(horizontal = 9.dp),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (client != null)
                            Action(I.Refresh, ui("刷新执行记录"), tint = muted, click = state::refreshDetail)
                        Action(I.Close, ui("关闭"), tint = muted, click = state::dismiss)
                    }
                    val desc = child.str("description")
                    if (desc.isNotBlank() && desc != child.childTitle)
                        Text(
                            desc,
                            Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    ChildProgress(
                        state,
                        child,
                        client != null,
                        Modifier.padding(horizontal = 20.dp, vertical = 7.dp),
                    )
                    Box(Modifier.padding(vertical = 5.dp).fillMaxWidth().height(1.dp).background(palette.outlineVariant))
                    ChildHistory(m, state, Modifier.weight(1f))
                    val nested = state.find(child.str("parentSubagentId"))
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(palette.surfaceVariant.copy(alpha = .75f))
                            .clickable { state.openParent() }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(
                            nested?.str("provider") ?: parent.str("provider"),
                            size = 18.dp,
                        )
                        Text(
                            nested?.childTitle ?: parent.title,
                            Modifier.weight(1f).padding(horizontal = 8.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 14.sp,
                        )
                        Row(
                            Modifier.background(palette.surface, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Reply, null, Modifier.size(17.dp))
                            Text(ui("返回父会话"), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
    }
}

@Composable
internal fun ChildLine(state: Subagents, child: Json, online: Boolean, end: @Composable () -> Unit) {
    val nested = state.find(child.str("parentSubagentId"))
    Row(
        Modifier.fillMaxWidth()
            .clickable { state.showChild(child.id) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        ProviderIcon(child.str("provider"), size = 23.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                child.childTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
            )
            val desc =
                listOfNotNull(nested?.childTitle, child.str("description"), child.str("subtitle"))
                    .filter { it.isNotBlank() && it != child.childTitle }
                    .distinct()
                    .joinToString(" · ")
            if (desc.isNotEmpty())
                Text(
                    desc,
                    color = muted,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            ChildProgress(state, child, online)
        }
        end()
        Icon(I.ChevronRight, null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
private fun ChildProgress(
    state: Subagents,
    child: Json,
    online: Boolean,
    modifier: Modifier = Modifier,
) {
    var now by remember(child.id) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(online, child.runningChild, child.str("createdAt")) {
        if (online && child.runningChild && child.str("createdAt").isNotEmpty())
            while (true) {
                now = System.currentTimeMillis()
                delay(1000)
            }
    }
    val status = if (!online) "offline" else child.str("status")
    val text =
        when (status) {
            "running" -> ui("运行中")
            "completed" -> ui("已完成")
            "failed" -> ui("失败")
            "canceled" -> ui("已取消")
            "offline" -> ui("离线 · 上次同步")
            else -> ui("启动记录")
        }
    val elapsed = if (online) childElapsed(child, now) else ""
    val action = if (status == "running") state.nowDoing(child.id) else ""
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (status == "completed") Icon(I.CheckCircle, null, Modifier.size(14.dp), tint = green)
        else
            StatusDot(
                when (status) {
                    "failed" -> "error"
                    "running",
                    "offline" -> status
                    else -> "idle"
                },
                size = 13.dp,
            )
        Text(
            listOf(text, elapsed, action).filter { it.isNotEmpty() }.joinToString(" · "),
            color = if (status == "failed") palette.error else muted,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChildHistory(m: PaseoModel, state: Subagents, modifier: Modifier) {
    val client = m.daemon
    val log = state.history
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val child = state.find(state.selected)
    val rows =
        remember(log.rows, child?.str("status"), child?.str("updatedAt")) {
            streamRows(settledChildRows(log.rows, child)).asReversed()
        }
    val list = rememberLazyListState()
    LaunchedEffect(client, log, state.detailRevision) {
        if (client != null && TrackAccess(m.info).provider) state.loadHistory(client)
    }
    LaunchedEffect(log.needsRefresh, log.loading, client) {
        if (client != null && log.needsRefresh && !log.loading) {
            delay(200)
            state.refreshDetail()
        }
    }
    var following by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to !list.canScrollBackward }
            .collect { (moving, end) -> if (moving || end) following = end }
    }
    LaunchedEffect(rows.firstOrNull()?.id) {
        if (following && !list.isScrollInProgress && rows.isNotEmpty()) list.requestScrollToItem(0)
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Top),
        ) {
            items(rows, key = { it.id }, contentType = { it.type }) { row ->
                StreamMessage(
                    m,
                    row,
                    readOnly = true,
                    onSubagent = state::openLaunch,
                    running = client != null && child?.runningChild == true,
                    listState = list,
                )
            }
            if (log.cursor != null)
                item("older") {
                    LinkButton(
                        onClick = { scope.launch { client?.let { state.loadHistory(it, true) } } },
                        enabled = client != null && TrackAccess(m.info).provider && !log.loading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (client == null) ui("离线，无法加载更多")
                            else if (log.loading) ui("正在加载…") else ui("加载更早的记录")
                        )
                    }
                }
        }
        if (rows.isEmpty())
            Box(Modifier.align(Alignment.Center)) {
                when {
                    client == null -> Empty(I.CloudOff, ui("离线，无法获取执行记录"))
                    log.loading ->
                        Spinner(Modifier.size(24.dp), strokeWidth = 2.dp)
                    log.failure -> Empty(I.SyncProblem, ui("暂时无法读取执行记录"), ui("点右上角刷新，或返回父会话"))
                    else -> Empty(I.HourglassEmpty, ui("暂无执行记录"))
                }
            }
        else {
            if (log.failure && client != null)
                LinkButton(
                    state::refreshDetail,
                    Modifier.align(Alignment.TopCenter).background(palette.surface, CircleShape),
                ) {
                    Text(ui("同步失败 · 重试"))
                }
            if (list.canScrollBackward)
                Action(
                    I.ArrowDownward,
                    ui("跳到最新记录"),
                    Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .background(palette.surfaceVariant, CircleShape),
                ) {
                    scope.launch {
                        if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
                    }
                }
        }
    }
}
