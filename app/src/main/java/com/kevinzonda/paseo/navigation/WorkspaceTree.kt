package com.kevinzonda.paseo.navigation

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.PopupPositionProvider
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui.keepPanelStill
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.feature.workspace.*

private val TabIndent = 32.dp

internal data class WorkspaceSummaryRow(
    val group: WorkspaceGroup,
    val agents: Map<String, Json>,
    val recent: Json?,
    val history: List<Json>,
    val attention: Json?,
    val serverId: String,
    val soleParent: Json?,
) {
    val empty get() = group.tabs.isEmpty() && agents.isEmpty()
    val currentAgent get() = group.current?.let { if (it.kind == TabKind.Agent) agents[it.id] else null } ?: recent
    // A single open tab can still have siblings in history. A lone untabbed chat opens directly too.
    val singleChat get() = if (group.tabs.size <= 1 && history.isEmpty()) currentAgent else null
    // A collapsed row titled after a conversation must not borrow the status of its siblings.
    fun indicator(workspaceTitle: Boolean, expanded: Boolean): Json? = when {
        !workspaceTitle -> currentAgent
        expanded -> null
        else -> attention ?: currentAgent
    }
    val otherAttention get() = attention?.takeIf { it.id != currentAgent?.id }
}

internal fun workspaceIdentity(workspace: Json): String {
    val title = workspace.title
    val branch = workspace.str("branch")
    return if (title == workspace.str("projectDisplayName", title) && branch.isNotBlank()) branch else title
}

// The host lists conversations, while the local tab book records what is open.
// Never turn a closed conversation back into a tab until the user explicitly opens it.
internal fun workspaceSummary(
    section: NavigationWorkspace, saved: WorkspaceGroup, serverId: String = "",
): WorkspaceSummaryRow {
    val agents = section.agents.associateBy { it.id }
    val tabs = saved.tabs.filter { it.kind != TabKind.Agent || it.id in agents }
    val selected = tabs.firstOrNull { it.key == saved.selected } ?: tabs.firstOrNull()
    val group = WorkspaceGroup(tabs, selected?.key.orEmpty())
    val roots = sessionRoots(agents, serverId)
    val recent = if (selected == null) roots.mapNotNull(agents::get).maxByOrNull { it.str("updatedAt") } else null
    val opened = tabs.filter { it.kind == TabKind.Agent }.mapTo(mutableSetOf()) { it.id }
    val history = section.agents.filter { it.id !in opened && it.id != recent?.id }
    // Spawning a child must not turn a directly clickable conversation into a workspace folder.
    val soleParent = if (agents.size > 1 && tabs.all { it.kind == TabKind.Agent })
        roots.singleOrNull()?.let(agents::get) else null
    return WorkspaceSummaryRow(group, agents, recent, history, sessionAttention(section.agents), serverId, soleParent)
}

internal fun LazyListScope.newChatRow(
    key: String,
    closing: AnimationState<Float, AnimationVector1D>? = null,
    create: () -> Unit,
) {
    item(key) {
        Row(
            Modifier.navigationRow(this, closing).fillMaxWidth().clip(CouiShape(10.dp))
                .clickable(onClick = create).padding(start = TabIndent).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                Icon(I.Add, null, Modifier.size(17.dp), muted)
            }
            Hint(ui("新建会话"))
        }
    }
}

internal fun LazyListScope.workspaceRows(
    section: NavigationWorkspace,
    summary: WorkspaceSummaryRow,
    grouped: Boolean,
    expanded: Boolean,
    selected: Boolean,
    online: Boolean,
    closing: AnimationState<Float, AnimationVector1D>?,
    toggle: () -> Unit,
    switch: (WorkspaceTab) -> Unit,
    draftActions: (WorkspaceTab) -> Unit,
    open: (Json) -> Unit,
    more: (Json?) -> Unit,
    create: () -> Unit,
    narrow: Boolean = false,
    showProvider: Boolean = true,
    expandedParents: Set<String> = emptySet(),
    toggleParent: (String) -> Unit = {},
) {
    val workspace = section.workspace
    val prefix = "workspace/" + workspace.id
    val group = summary.group
    val parent = summary.soleParent
    val current = if (parent == null) group.current else group.tabs.find { it.id == parent.id }
    val multi = group.tabs.size > 1
    val single = parent ?: summary.singleChat
    // Expansion can outlive the second tab or conversation when it is closed or archived.
    val showingChildren = expanded && single == null
    val rows = if (showingChildren || parent != null) {
        val tabs = buildList {
            addAll(group.tabs)
            summary.recent?.let { add(WorkspaceTab(TabKind.Agent, it.id)) }
            summary.history.forEach { add(WorkspaceTab(TabKind.Agent, it.id)) }
        }
        sessionTree(tabs, summary.agents, summary.serverId, expandedParents)
    } else emptyList()
    // If a selected child is hidden, highlight the nearest visible ancestor without switching tabs.
    val activeKey = if (!selected) null else {
        val chat = summary.currentAgent
        val key = group.current?.key ?: chat?.let { WorkspaceTab(TabKind.Agent, it.id).key }
        if (chat == null || rows.isEmpty() || rows.any { it.tab.key == key }) key
        else {
            val ancestors = sessionAncestors(summary.agents, summary.serverId, chat.id).toSet()
            rows.firstOrNull { it.tab.kind == TabKind.Agent && it.tab.id in ancestors &&
                it.tab.id !in expandedParents }?.tab?.key
        }
    }
    item(prefix) {
        val active = if (parent != null) activeKey == rows.first().tab.key else selected && !showingChildren
        val agent = parent ?: summary.currentAgent
        val split = LocalWorkspaceLayout.current.split
        val namedWorkspace = single == null &&
            (grouped || workspace.title != workspace.str("projectDisplayName", workspace.title))
        val workspaceTitle = namedWorkspace || showingChildren || summary.empty
        val action = if (showingChildren) ui("收起") else ui("展开")
        // The action belongs to the row, even when a collapsed group previews its selected tab.
        val draft = current?.takeIf {
            !workspaceTitle && group.tabs.size == 1 && summary.agents.isEmpty() && it.kind == TabKind.Draft
        }
        val actions = {
            if (draft != null) draftActions(draft) else more(single)
        }
        val label = when {
            namedWorkspace -> if (split && grouped) workspaceIdentity(workspace) else workspace.title
            showingChildren || summary.empty -> if (multi) ui("工作区标签") else ui("会话")
            current != null -> tabTitle(current, agent, group)
            else -> agent?.title ?: workspace.title
        }
        val indicator = parent ?: summary.indicator(workspaceTitle, showingChildren)
        val status = indicator?.let { sessionStatus(it) }
        val state = if (status != null) navigationStatusLabel(status, indicator) else ""
        Row(
            Modifier.navigationRow(this, closing).fillMaxWidth().clip(CouiShape(12.dp))
                .background(if (active) accent.copy(.09f) else Color.Transparent)
                .combinedClickable(
                    onClickLabel = if (single != null) ui("打开会话") else action,
                    onLongClickLabel = when {
                        draft != null -> ui("草稿操作")
                        single != null -> ui("会话操作")
                        else -> ui("工作区操作")
                    },
                    onLongClick = actions,
                    onClick = {
                        when {
                            single == null -> toggle()
                            current != null -> switch(current)
                            else -> open(single)
                        }
                    },
                )
                .semantics {
                    this.selected = active
                    if (state.isNotEmpty()) stateDescription = state
                }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                when {
                    showingChildren || summary.empty -> Icon(I.AccountTree, null, Modifier.size(16.dp), muted)
                    !workspaceTitle && status != null -> SidebarSessionIcon(indicator, status, online, showProvider)
                    status != null -> StatusDot(status, size = 16.dp, animate = online)
                    current != null -> TabMark(current, agent, online)
                }
            }
            Column(Modifier.weight(1f).padding(end = 3.dp, top = 6.dp, bottom = 6.dp)) {
                Text(
                    label, fontSize = if (split) 14.sp else 16.sp,
                    lineHeight = if (split) 18.sp else TextUnit.Unspecified,
                    fontWeight = if (active || status == "unread") FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink,
                )
                val details = listOfNotNull(
                    state.takeIf { status == "approval" || status == "waiting" || status == "error" }
                        ?: workspace.workspaceWaitingLabel(),
                    workspace.values("labels").takeIf { it.isNotEmpty() }?.joinToString(" · "),
                )
                if (details.isNotEmpty()) Text(details.joinToString(" · "), fontSize = 12.sp,
                    lineHeight = if (split) 16.sp else TextUnit.Unspecified,
                    color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (parent != null) {
                SessionDisclosure(rows.first(), parent.id in expandedParents, online, actions, toggleParent)
            } else if (single == null) Row(
                Modifier.heightIn(min = 48.dp).widthIn(min = 44.dp).clip(CircleShape)
                    .combinedClickable(onClick = toggle, onLongClick = actions).semantics {
                        contentDescription = if (multi) ui("{0}，{1} 个标签", action, group.tabs.size)
                            else action + ui("会话")
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (multi) Text(
                    if (group.tabs.size > 99) "99+" else group.tabs.size.toString(),
                    Modifier.background(accent.copy(.1f), CircleShape)
                        .padding(horizontal = if (narrow) 3.dp else 6.dp, vertical = 2.dp),
                    color = accent, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium,
                )
                if (!workspaceTitle) summary.otherAttention?.let { other ->
                    val otherStatus = navigationStatus(other)
                    StatusDot(otherStatus, Modifier.semantics {
                        stateDescription = navigationStatusLabel(otherStatus, other)
                    }, 10.dp, animate = online)
                }
                val rotation by animateFloatAsState(
                    if (showingChildren) 180f else 0f,
                    if (LocalMotion.current) tween(PaseoMotion.Move) else snap(), label = "Workspace tabs",
                )
                Icon(I.ExpandMore, null, Modifier.size(17.dp).rotate(rotation), muted)
            }
            Action(I.Add, ui("在此新建会话"), Modifier.size(NavigationActionWidth), muted, create)
        }
    }
    if (!showingChildren && parent == null) return
    if (summary.empty) {
        newChatRow("$prefix/new", closing, create)
        return
    }
    val children = if (parent == null) rows else rows.drop(1)
    val depthOffset = if (parent == null) 0 else 1
    // Lazy rows draw their own connectors. Continue each ancestor's vertical line
    // across its expanded subtree only if that ancestor has a following sibling.
    val rails = IntArray(children.size)
    var mask = 0
    children.forEachIndexed { index, row ->
        val depth = (row.depth - depthOffset).coerceAtMost(MaxIndent)
        val bit = 1 shl depth
        mask = mask and (bit - 1)
        rails[index] = mask
        if (!row.lastSibling) mask = mask or bit
    }
    val openKeys = group.tabs.mapTo(mutableSetOf()) { it.key }
    itemsIndexed(children, key = { _, row -> "$prefix/tab/${row.tab.key}" }) { index, row ->
        val tab = row.tab
        val agent = if (tab.kind == TabKind.Agent) summary.agents[tab.id] else null
        val opened = tab.key in openKeys
        val active = tab.key == activeKey
        val depth = (row.depth - depthOffset).coerceAtMost(MaxIndent)
        val indent = sessionIndent(depth)
        val status = agent?.let { sessionStatus(it) }
        val state = if (agent != null && status != null) navigationStatusLabel(status, agent) else null
        val color = muted.copy(alpha = .32f)
        Row(
            Modifier.navigationRow(this, closing).fillMaxWidth().drawBehind {
                fun guide(level: Int) = NavigationLeadingWidth.toPx() / 2 +
                    if (level == 0) 0f else TabIndent.toPx() + sessionIndent(level - 1).toPx()
                for (level in 0 until depth) {
                    if (rails[index] and (1 shl level) != 0) {
                        val line = guide(level)
                        drawLine(color, Offset(line, 0f), Offset(line, size.height), 1.dp.toPx())
                    }
                }
                val x = guide(depth)
                val y = size.height / 2
                val r = 7.dp.toPx()
                val path = Path().apply {
                    moveTo(x, 0f)
                    lineTo(x, y - r)
                    quadraticTo(x, y, x + r, y)
                    lineTo(x + r + 3.dp.toPx(), y)
                    if (!row.lastSibling) {
                        moveTo(x, y - r)
                        lineTo(x, size.height)
                    }
                }
                drawPath(path, color, style = Stroke(1.dp.toPx(), cap = StrokeCap.Round))
            }.padding(start = TabIndent + indent).clip(CouiShape(10.dp))
                .background(if (active) accent.copy(.09f) else Color.Transparent)
                .combinedClickable(
                    onLongClickLabel = when {
                        tab.kind == TabKind.Draft -> ui("草稿操作")
                        agent != null -> ui("会话操作")
                        else -> null
                    },
                    onLongClick = when {
                        tab.kind == TabKind.Draft -> ({ draftActions(tab) })
                        agent != null -> ({ more(agent) })
                        else -> null
                    },
                    onClick = { if (opened) switch(tab) else agent?.let(open) },
                ).semantics {
                    this.selected = active
                    if (state != null) stateDescription = state
                }
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                if (agent != null && status != null) SidebarSessionIcon(agent, status, online, showProvider)
                else TabMark(tab, agent, online)
            }
            Text(tabTitle(tab, agent, group), Modifier.weight(1f).padding(end = 9.dp),
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (active) accent else ink,
                fontWeight = if (active || status == "unread") FontWeight.Medium else FontWeight.Normal)
            if (state != null && (status == "error" || status == "approval" || status == "waiting"))
                Text(state, Modifier.padding(end = 9.dp), fontSize = 11.sp,
                    color = when (status) {
                        "error" -> palette.error
                        "approval" -> if (LocalDark.current) Color(0xffffb849) else Color(0xff985100)
                        else -> muted
                    })
            if (row.childCount > 0) SessionDisclosure(
                row, tab.id in expandedParents, online, { more(agent) }, toggleParent,
            )
        }
    }
}

private const val MaxIndent = 3
internal fun sessionIndent(depth: Int) = (depth.coerceAtMost(MaxIndent) * 26).dp

@Composable
internal fun SessionDisclosure(
    row: SessionTreeRow, expanded: Boolean, online: Boolean, more: () -> Unit, toggle: (String) -> Unit,
) {
    val action = if (expanded) ui("收起子代理（{0}）", row.childCount) else ui("展开子代理（{0}）", row.childCount)
    val rotation by animateFloatAsState(
        if (expanded) 180f else 0f,
        if (LocalMotion.current) tween(PaseoMotion.Move) else snap(), label = "Subagents",
    )
    Row(
        Modifier.heightIn(min = 44.dp).widthIn(min = 48.dp).clip(CircleShape)
            .combinedClickable(role = Role.Button, onClick = { toggle(row.tab.id) }, onLongClick = more)
            .semantics { contentDescription = action }
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
    ) {
        row.attention?.let {
            val status = navigationStatus(it)
            StatusDot(status, Modifier.semantics {
                stateDescription = navigationStatusLabel(status, it)
            }, 10.dp, animate = online)
        }
        Text(if (row.childCount > 99) "99+" else row.childCount.toString(), Modifier.clearAndSetSemantics {},
            fontSize = 12.sp, color = muted, fontWeight = FontWeight.Medium)
        Icon(I.ExpandMore, null, Modifier.size(17.dp).rotate(rotation), muted)
    }
}

@Composable
internal fun SidebarSessionIcon(agent: Json, status: String, online: Boolean, showProvider: Boolean) {
    val provider = agent.str("provider")
    if (showProvider && provider.isNotBlank()) {
        ProviderMark(provider, status.takeUnless { it == "idle" }, online)
    } else {
        StatusDot(status, size = 16.dp, animate = online)
    }
}

@Composable
private fun ProviderMark(provider: String, status: String?, online: Boolean) {
    Box(Modifier.size(19.dp)) {
        ProviderIcon(provider, size = 18.dp)
        if (status != null) StatusDot(status,
            Modifier.align(Alignment.BottomEnd).offset(2.dp, 1.dp).background(palette.surface, CircleShape),
            9.dp, animate = online)
    }
}

@Composable
private fun TabMark(tab: WorkspaceTab, agent: Json?, online: Boolean) {
    when (tab.kind) {
        TabKind.Agent -> ProviderMark(agent?.str("provider").orEmpty(), agent?.let { sessionStatus(it) }, online)
        TabKind.Draft -> DraftMark(tab.id, 18.dp)
        TabKind.Terminal -> Icon(I.Terminal, ui("终端"), Modifier.size(18.dp), muted)
    }
}

internal fun blankDraftKeys(tabs: List<WorkspaceTab>) = tabs.mapNotNull { tab ->
    if (tab.kind == TabKind.Draft && tab.title.isBlank() && tab.fields().str("prompt").isBlank())
        tab.key else null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BlankDraftTab(active: Boolean, number: Int?, context: String, onClick: () -> Unit) {
    val label = ui("新建会话") + (number?.let { " $it" } ?: "")
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val position = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ) = IntOffset(
                (anchorBounds.center.x - popupContentSize.width / 2)
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                anchorBounds.bottom + gap,
            )
        }
    }
    BasicTooltipBox(
        positionProvider = position,
        state = rememberBasicTooltipState(),
        focusable = false,
        tooltip = {
            Text(label, Modifier.background(ink, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
                color = palette.surface, fontSize = 13.sp)
        },
    ) {
        val tint = if (active) accent else muted
        Row(
            Modifier.clip(CircleShape).background(if (active) accent.copy(.115f) else Color.Transparent)
                .clickable(role = Role.Tab, onClick = onClick)
                .semantics {
                    selected = active
                    contentDescription = if (context.isBlank()) label else "$label · $context"
                }
                .heightIn(min = 42.dp).widthIn(min = 44.dp).padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            Icon(I.EditNote, null, Modifier.size(19.dp), tint)
            if (number != null) Text(number.toString(), Modifier.clearAndSetSemantics {},
                fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}

@Composable
internal fun WorkspaceTabStrip(
    m: PaseoModel,
    modifier: Modifier = Modifier,
    workspaceLabel: String = m.space?.title.orEmpty(),
) {
    val group = m.tabs.group
    val guard = navigationGuard(m)
    val host = m.activeSession?.host?.name.orEmpty()
    val showContext = !LocalSessionsShown.current && (workspaceLabel.isNotBlank() || host.isNotBlank())
    val selected = group.tabs.indexOfFirst { it.key == group.selected }.coerceAtLeast(0)
    val state = rememberLazyListState(selected)
    val blanks = remember(group.tabs) { blankDraftKeys(group.tabs) }
    val viewportWidth by remember(state) { derivedStateOf { state.layoutInfo.viewportSize.width } }
    LaunchedEffect(group.selected, selected, showContext, blanks, viewportWidth) {
        val layout = state.layoutInfo
        val item = layout.visibleItemsInfo.find { it.index == selected }
        if (item == null || item.offset < layout.viewportStartOffset ||
            item.offset + item.size > layout.viewportEndOffset) state.scrollToItem(selected)
    }
    LazyRow(
        modifier.keepPanelStill(), state = state, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(group.tabs, key = { it.key }) { tab ->
            val active = tab.key == group.selected && (m.page != Page.Terminal || m.tabs.terminalId.isNotEmpty())
            val withContext = active && showContext
            val blank = blanks.indexOf(tab.key)
            if (blank >= 0 && tab.id !in m.tabs.deliveries) {
                BlankDraftTab(
                    active, if (blanks.size > 1) blank + 1 else null,
                    if (withContext) listOf(workspaceLabel, host).filter { it.isNotBlank() }.distinct().joinToString(" · ") else "",
                ) { guard { m.tabs.switch(tab) } }
                return@items
            }
            val agent = if (tab.kind == TabKind.Agent) remember(m, tab.id) {
                derivedStateOf(structuralEqualityPolicy()) { m.agentsById[tab.id] }
            }.value else null
            Row(
                Modifier.clip(CircleShape).background(if (active) accent.copy(.115f) else Color.Transparent)
                    .clickable(role = Role.Tab) { guard { m.tabs.switch(tab) } }
                    .semantics { this.selected = active }
                    .heightIn(min = 42.dp).widthIn(max = if (withContext) 226.dp else 194.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TabMark(tab, agent, m.daemon != null)
                Column {
                    Text(
                        tabTitle(tab, agent, group), fontSize = 14.sp, maxLines = 1,
                        lineHeight = if (withContext) 17.sp else TextUnit.Unspecified,
                        overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) accent else muted,
                    )
                    if (withContext) WorkspaceCaption(workspaceLabel, host)
                }
            }
        }
    }
}
