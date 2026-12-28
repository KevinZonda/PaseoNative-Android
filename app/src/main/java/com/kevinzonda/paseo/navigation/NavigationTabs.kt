package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.createTerminal
import com.kevinzonda.paseo.core.protocol.listTerminals
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.feature.terminal.canWriteTerminal
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab

@Composable
internal fun navigationGuard(m: PaseoModel): (() -> Unit) -> Unit = { action ->
    if (m.uploading || m.sending || m.tabs.submitting) m.error = ui("请等待发送完成") else action()
}

@Composable
internal fun TabCount(count: Int, label: String, click: () -> Unit) {
    Box(
        Modifier.size(40.dp).tactile(click).semantics { contentDescription = ui("{0}，{1} 个标签", label, count) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(21.dp).border(1.65.dp, ink, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (count > 99) "99+" else count.toString(),
                fontWeight = FontWeight.SemiBold,
                fontSize = if (count > 99) 9.sp else 12.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun NavigationTabs(
    m: PaseoModel,
    trigger: @Composable (Int, () -> Unit) -> Unit = { count, open ->
        TabCount(count, ui("工作区标签"), open)
    },
) {
    val host = m.active?.uid ?: return
    val group = m.tabs.group
    var show by remember(host, m.workspaceId) { mutableStateOf(false) }
    var workspaceActions by remember(host, m.workspaceId) { mutableStateOf(false) }
    var discard by remember(host, m.workspaceId) { mutableStateOf(emptySet<String>()) }
    val online = m.daemon != null
    val guard = navigationGuard(m)
    fun dismiss() {
        show = false
        workspaceActions = false
    }
    fun close(keys: Set<String>) {
        if (group.tabs.any { it.key in keys && it.kind == TabKind.Draft }) discard = keys
        else {
            dismiss()
            m.tabs.close(keys)
        }
    }
    trigger(group.tabs.size) { guard { show = true } }
    if (!show) return
    val workspace = m.space
    val hasTerms = m.info.workspaceAllows("workspace.read") && group.tabs.any { it.kind == TabKind.Terminal }
    LaunchedEffect(workspace?.id, m.daemon, hasTerms) {
        val c = m.daemon ?: return@LaunchedEffect
        if (!hasTerms || workspace == null) return@LaunchedEffect
        try {
            val result = c.listTerminals(workspace.id)
            if (m.daemon === c && result.has("terminals"))
                m.tabs.snapshot(workspace.id, result.rows("terminals"))
        } catch (e: Exception) {
            m.report(e)
        }
    }
    PaseoSheet(
        ::dismiss,
        title = m.space?.title?.takeIf { it.isNotBlank() } ?: ui("工作区标签"),
        trailing = sheetAction(I.MoreVert, ui("工作区操作")) { workspaceActions = true },
    ) {
        val height = LocalWindowInfo.current.containerSize.height
        val limit = with(LocalDensity.current) { (height * .48f).toDp() }.coerceIn(92.dp, 480.dp)
        val list =
            rememberLazyListState(
                group.tabs.indexOfFirst { it.key == group.selected }.coerceAtLeast(0)
            )
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = limit),
            state = list,
        ) {
            items(group.tabs, key = { it.key }) { tab ->
                val agent =
                    if (tab.kind == TabKind.Agent) m.agents.find { it.id == tab.id } else null
                val ended = tab.kind == TabKind.Terminal && m.tabs.ended(tab.id)
                val active =
                    tab.key == group.selected &&
                        (m.page != Page.Terminal || m.tabs.terminalId.isNotEmpty())
                val title = tabTitle(tab, agent, group)
                Row(
                    Modifier.navigationRow(this).fillMaxWidth().padding(horizontal = 6.dp)
                        .clip(CouiShape(15.dp))
                        .then(if (active) Modifier.background(accent.copy(.09f)) else Modifier)
                        .clickable {
                            guard {
                                dismiss()
                                m.tabs.switch(tab)
                            }
                        }
                        .semantics { this.selected = active }
                        .heightIn(min = 50.dp)
                        .padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        when (tab.kind) {
                            TabKind.Agent -> {
                                ProviderIcon(agent?.str("provider").orEmpty())
                                StatusDot(
                                    if (agent != null) navigationStatus(agent)
                                    else "offline",
                                    Modifier.align(Alignment.BottomEnd)
                                        .offset(3.dp, 3.dp)
                                        .background(palette.surface, CircleShape),
                                    11.dp, animate = online,
                                )
                            }
                            TabKind.Terminal ->
                                Icon(I.Terminal, ui("终端"), Modifier.size(22.dp), tint = muted)
                            TabKind.Draft ->
                                Icon(I.EditNote, ui("新会话草稿"), Modifier.size(23.dp), tint = muted)
                        }
                    }
                    Text(
                        title,
                        Modifier.weight(1f).padding(horizontal = 11.dp),
                        color = if (ended) muted else if (active) accent else ink,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (ended) Hint(ui("已结束"))
                    if (active) Icon(I.Check, ui("当前标签"), Modifier.size(19.dp), tint = accent)
                    TabMenu(tab, title, group, ::close)
                }
            }
        }
        if (group.tabs.isEmpty()) Hint(ui("当前工作区还没有打开的标签"), Modifier.padding(18.dp))
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(muted.copy(alpha = .12f)))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TabAction(I.EditNote, ui("新建会话"), true) {
                dismiss()
                m.navigate(Page.NewChat)
            }
            TabAction(
                I.Terminal,
                if (m.tabs.creatingTerminal) ui("正在创建") else ui("新建终端"),
                online && workspace != null && m.info.canWriteTerminal() && !m.tabs.creatingTerminal,
            ) {
                dismiss()
                m.tabs.createTerminal()
            }
        }
    }
    if (workspaceActions) {
        Sheet(ui("工作区操作"), { workspaceActions = false }) {
            if (online && workspace != null && m.info.workspaceAllows("workspace.read"))
                Line(I.Terminal, ui("查看工作区终端")) {
                    dismiss()
                    m.tabs.showTerminals()
                }
            Line(I.GridView, ui("所有工作区")) {
                dismiss()
                m.home()
            }
        }
    }
    if (discard.isNotEmpty()) {
        val keys = discard
        val count = group.tabs.count { it.key in keys && it.kind == TabKind.Draft }
        Confirm(ui("丢弃草稿？"), ui("将移除 {0} 个未发送的会话草稿。已有会话和终端会保留。", count), { discard = emptySet() }, ui("丢弃并关闭")) {
            dismiss()
            m.tabs.close(keys)
        }
    }
}

@Composable
private fun TabMenu(tab: WorkspaceTab, title: String, group: WorkspaceGroup, close: (Set<String>) -> Unit) {
    val anchor = rememberCouiMenuAnchor()
    var open by remember { mutableStateOf(false) }
    Box {
        Action(I.MoreHoriz, ui("{0} 的更多操作", title), Modifier.couiMenuAnchor(anchor), muted) {
            anchor.open { open = true }
        }
        Menu(
            expanded = open,
            anchor = anchor,
            onDismissRequest = { open = false },
            headerText = when (tab.kind) {
                TabKind.Agent -> ui("保留会话记录和草稿")
                TabKind.Terminal -> ui("不结束终端进程")
                TabKind.Draft -> ui("丢弃未发送的草稿")
            },
            items = buildList<CouiMenuItem<Boolean>> {
                add(CouiMenuItem(false, ui("关闭标签"), I.Close))
                if (group.tabs.size > 1) add(CouiMenuItem(true, ui("关闭其他标签"), I.TabUnselected))
            },
            onItemClick = { item ->
                open = false
                close(if (item.value) group.tabs.map { it.key }.toSet() - tab.key else setOf(tab.key))
            },
        )
    }
}

internal fun tabTitle(tab: WorkspaceTab, agent: Json?, group: WorkspaceGroup) =
    when (tab.kind) {
        TabKind.Agent -> agent?.title ?: ui("会话暂不可用")
        TabKind.Terminal -> group.terminalTitle(tab)
        TabKind.Draft -> tab.title.ifBlank { tab.fields().str("prompt").ifBlank { ui("新建会话") } }
    }

@Composable
private fun RowScope.TabAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    click: () -> Unit,
) {
    PaseoButton(
        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        onClick = click,
        enabled = enabled,
        style = CouiButtonStyle.Secondary,
        colors = CouiButtonDefaults.secondaryColors(),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontWeight = FontWeight.Medium, fontSize = 15.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
