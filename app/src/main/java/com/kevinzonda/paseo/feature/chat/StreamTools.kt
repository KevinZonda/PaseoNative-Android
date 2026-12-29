package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.RichCodeBlock
import com.kevinzonda.paseo.navigation.StatusDot
import com.kevinzonda.paseo.ui.activityCoverage
import kotlinx.coroutines.delay

internal enum class ToolKind(private val source: String) {
    Command("执行命令"),
    Read("读取"),
    Write("写入"),
    Edit("修改"),
    Search("搜索"),
    Fetch("访问"),
    Setup("准备工作树"),
    Agent("子代理"),
    Plan("更新计划"),
    Other("工具调用");

    val label get() = ui(source)
}

private fun ToolKind.icon(): ImageVector =
    when (this) {
        ToolKind.Command -> I.Terminal
        ToolKind.Read -> I.Description
        ToolKind.Write -> I.NoteAdd
        ToolKind.Edit -> I.Edit
        ToolKind.Search -> I.Search
        ToolKind.Fetch -> I.Language
        ToolKind.Agent -> I.AccountTree
        ToolKind.Setup -> I.ForkRight
        ToolKind.Plan -> I.Checklist
        ToolKind.Other -> I.Build
    }

private val directSearch = Regex("""(?:^|[_.:/])(?:web_search|llm_context)$""", RegexOption.IGNORE_CASE)

internal fun toolKind(row: Entry): ToolKind =
    if (row.isLaunch) ToolKind.Agent
    else
        when (row.item.obj("detail").str("type")) {
            "shell" -> ToolKind.Command
            "read" -> ToolKind.Read
            "write" -> ToolKind.Write
            "edit" -> ToolKind.Edit
            "search" -> ToolKind.Search
            "fetch" -> ToolKind.Fetch
            "worktree_setup" -> ToolKind.Setup
            "plan" -> ToolKind.Plan
            else ->
                if (directSearch.containsMatchIn(row.item.str("name").trim())) ToolKind.Search
                else ToolKind.Other
        }

private fun Json.toolFilePath() = str("filePath", str("path")).replace('\\', '/')

internal fun toolSubject(row: Entry, kind: ToolKind): String {
    val d = row.item.obj("detail")
    return when (kind) {
            ToolKind.Command -> d.str("command")
            ToolKind.Read,
            ToolKind.Write,
            ToolKind.Edit -> d.toolFilePath().substringAfterLast('/')
            ToolKind.Search -> d.str("query", d.str("label", d.str("text", row.item.str("name"))))
            ToolKind.Fetch -> d.str("url")
            ToolKind.Setup -> d.str("branchName")
            ToolKind.Agent -> d.str("description", d.str("subAgentType", d.str("childSessionId")))
            ToolKind.Plan -> d.str("text")
            ToolKind.Other -> d.str("label", d.str("text", row.item.str("name")))
        }
        .lineSequence()
        .firstOrNull()
        ?.take(160)
        .orEmpty()
}

/** Keep reads separate from writes. Missing paths represent independent operations. */
private class FileActivity {
    private val paths = hashSetOf<String>()
    private var unnamed = 0

    fun record(row: Entry) {
        val path = row.item.obj("detail").toolFilePath()
        if (path.isEmpty()) unnamed++ else paths.add(path)
    }

    val count get() = paths.size + unnamed
    val allNamed get() = unnamed == 0
}

internal fun toolSummary(tools: List<Entry>): String {
    val reads = FileActivity()
    val writes = FileActivity()
    var failedWrites = 0
    var canceledWrites = 0
    var pendingWrites = 0
    var unknownWrites = 0
    var commands = 0
    var searches = 0
    var other = 0
    var reasoning = false
    for (row in tools) {
        if (row.type == "reasoning") reasoning = true
        if (row.type != "tool_call") continue
        when (toolKind(row)) {
            ToolKind.Command -> commands++
            ToolKind.Read -> reads.record(row)
            ToolKind.Write, ToolKind.Edit -> when (row.toolStatus) {
                "completed" -> writes.record(row)
                "failed" -> failedWrites++
                "canceled" -> canceledWrites++
                "running" -> pendingWrites++
                else -> unknownWrites++
            }
            ToolKind.Search, ToolKind.Fetch -> searches++
            else -> other++
        }
    }
    return buildList<String> {
            fun addActivity(count: Int, one: String, many: String) {
                if (count == 1) add(ui(one))
                else if (count > 1) add(ui(many, displayCount(count)))
            }
            addActivity(commands, "运行了 1 条命令", "运行了 {0} 条命令")
            if (reads.allNamed) addActivity(reads.count, "读取了 1 个文件", "读取了 {0} 个文件")
            else addActivity(reads.count, "读取了 1 次", "读取了 {0} 次")
            if (writes.allNamed) addActivity(writes.count, "修改了 1 个文件", "修改了 {0} 个文件")
            else addActivity(writes.count, "修改了 1 次", "修改了 {0} 次")
            if (failedWrites > 0) add(ui("{0} 次修改失败", displayCount(failedWrites)))
            if (canceledWrites > 0) add(ui("{0} 次修改已取消", displayCount(canceledWrites)))
            if (pendingWrites > 0) add(ui("{0} 次修改进行中", displayCount(pendingWrites)))
            if (unknownWrites > 0) add(ui("{0} 次修改结果未知", displayCount(unknownWrites)))
            addActivity(searches, "执行了 1 次检索", "执行了 {0} 次检索")
            addActivity(other, "执行了 1 次其他操作", "执行了 {0} 次其他操作")
            if (isEmpty() && reasoning) add(ui("思考过程"))
        }
        .joinToString(ui("，"))
}

private const val ToolGapMs = 300L

// Keep the handoff with the first call even when the row becomes a group. Only the
// visible label subscribes to the shared clock, so a covered row doesn't request frames.
// Only bridge an observed completion. Old history must never start a new sweep.
@Composable
internal fun rememberToolSweep(
    running: Boolean,
    enabled: Boolean,
    bridge: Boolean,
): ActivityCycle? {
    if (!enabled || (!running && !bridge)) return null
    var retained by remember { mutableStateOf(running) }
    if (!running && !retained) return null
    LaunchedEffect(running) {
        if (!running) delay(ToolGapMs)
        retained = running
    }
    return ActivityCycle.Running
}

@Composable
private fun ToolStatus(status: String) {
    when (status) {
        "running" -> Icon(I.Schedule, ui("运行中"), Modifier.size(15.dp), tint = accent)
        "failed" -> Icon(I.ErrorOutline, ui("失败"), Modifier.size(16.dp), tint = palette.error)
        "canceled" -> Icon(I.Block, ui("已取消"), Modifier.size(15.dp), tint = muted)
        "completed" -> Icon(I.Check, ui("完成"), Modifier.size(15.dp), tint = green)
    }
}

@Composable
private fun SubagentStatusIcon(status: String?) {
    val description = when (status) {
        "running" -> ui("运行中")
        "completed" -> ui("已完成")
        "failed" -> ui("失败")
        "canceled" -> ui("已取消")
        else -> return
    }
    Box(Modifier.size(16.dp).clearAndSetSemantics { contentDescription = description }) {
        if (LocalMotion.current) {
            AnimatedContent(
                targetState = status,
                transitionSpec = {
                    val spec = tween<Float>(PaseoMotion.Fade)
                    (fadeIn(spec) + scaleIn(spec, initialScale = .8f)) togetherWith
                        (fadeOut(spec) + scaleOut(spec, targetScale = .8f))
                },
                label = "Subagent status",
            ) { SubagentGlyph(it) }
        } else SubagentGlyph(status)
    }
}

@Composable
private fun SubagentGlyph(status: String) {
    val size = Modifier.size(16.dp)
    when (status) {
        "running" -> StatusDot("running", size = 16.dp)
        "completed" -> Icon(I.Check, null, size, tint = green)
        "failed" -> Icon(I.CircleX, null, size, tint = palette.error)
        "canceled" -> Icon(I.RemoveCircleOutline, null, size, tint = muted)
    }
}

/** One touch target for the entire row; the icon and text do not capture nested clicks. */
@Composable
internal fun StreamDisclosure(
    icon: ImageVector,
    text: String,
    expanded: Boolean,
    click: () -> Unit,
    tint: Color = muted,
    detail: String = "",
    reserveDetail: Boolean = false,
    leaf: Boolean = false,
    sweep: ActivityCycle? = null,
    running: Boolean = false,
    showChevron: Boolean = true,
    animateIcon: Boolean = false,
    end: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 42.dp)
            .semantics {
                if (!leaf) {
                    val disclosure = if (expanded) ui("已展开") else ui("已收起")
                    stateDescription = if (running) ui("运行中") + ui("，") + disclosure else disclosure
                } else if (running) stateDescription = ui("运行中")
            }
            .clickable(onClick = click)
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (animateIcon && LocalMotion.current) {
            androidx.compose.animation.Crossfade(icon, animationSpec = tween(PaseoMotion.Fade), label = "Turn icon") {
                Icon(it, null, Modifier.size(17.dp), tint = tint)
            }
        } else Icon(icon, null, Modifier.size(17.dp), tint = tint)
        val labels = Modifier.weight(1f)
        val base = if (sweep != null) palette.sweepBase else null
        val labelModifier = if (sweep != null) {
            val cover = activityCoverage()
            val tracked = labels.wrapContentWidth(Alignment.Start).then(cover?.modifier ?: Modifier)
            if (cover?.hidden == true) tracked else tracked.textSweep(activityPhase(sweep), palette.sweepPeak)
        } else labels
        Column(labelModifier) {
            Text(
                text,
                color = base ?: tint,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotBlank() || reserveDetail) {
                // Empty text can measure shorter than a line with fallback fonts. Keep
                // the previous glyph metrics through the gap, without showing or announcing it.
                val lastDetail = remember { mutableStateOf(detail) }
                if (!reserveDetail) SideEffect { lastDetail.value = detail }
                Text(
                    if (reserveDetail) lastDetail.value else detail,
                    modifier = if (reserveDetail) Modifier.clearAndSetSemantics {} else Modifier,
                    color = if (reserveDetail) Color.Transparent else base ?: muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        end()
        if (showChevron) {
            val angle by animateFloatAsState(
                if (expanded && !leaf) 90f else 0f,
                tween(if (LocalMotion.current) 170 else 0),
                label = ui("工具详情"),
            )
            Icon(I.ChevronRight, null, Modifier.size(17.dp).rotate(angle), tint = muted)
        }
    }
}

@Composable
internal fun StreamToolGroup(
    entries: List<Entry>,
    connected: Boolean,
    highlight: String,
    onSubagent: ((Entry) -> Unit)?,
    turnActive: Boolean = true,
    pin: (settled: Boolean) -> Unit,
) {
    val inspector = LocalToolInspector.current
    val first = entries.first()
    val group = first.id
    val active = remember(entries) { entries.lastOrNull { it.toolStatus == "running" } }
    val sweep = if (first.isLaunch) null else key(group) {
        rememberToolSweep(
            running = active != null,
            enabled = connected && LocalMotion.current,
            // Parallel calls keep their start position when a newer completion arrives.
            bridge = active == null && turnActive && connected && LocalMotion.current &&
                remember(entries) { entries.maxBy { it.seqEnd }.toolStatus == "completed" },
        )
    }
    val single = entries.size == 1
    // The sheet or tablet pane owns expansion and search state. Scrolling a
    // group header into view shouldn't also create an inline log reader.
    if (inspector != null) {
        if (single) {
            ToolEntry(first, connected, first.id == highlight, onSubagent, pin, inspector = inspector, groupSweep = sweep)
        } else {
            ToolGroupHeader(entries, active, sweep, expanded = false, leaf = true) { inspector.open(entries) }
        }
        return
    }
    // A second live call moves the open inline reader under a group header. Keep the
    // original composition, including its wrap, line numbers and expanded log state.
    val startedSingle = remember(group) { single }
    val firstExpanded = rememberSaveable(group) { mutableStateOf(single && first.id == highlight) }
    val drawFirst by rememberUpdatedState<@Composable () -> Unit> {
        ToolEntry(
            first, connected, single && first.id == highlight, onSubagent, pin,
            inDetails = !single, groupSweep = sweep, expandedState = firstExpanded,
        )
    }
    val firstReader = remember(group) { movableContentOf { drawFirst() } }
    if (single) {
        firstReader()
        return
    }
    var expanded by rememberSaveable(group) { mutableStateOf(firstExpanded.value) }
    var visible by rememberSaveable(group) { mutableIntStateOf(24) }
    // A search hit inside a collapsed group opens the right child, even when it was beyond
    // the display limit. Only the matching row appears first for precise search positioning.
    var focus by rememberSaveable(group) { mutableStateOf("") }
    if (highlight.isNotEmpty()) LaunchedEffect(highlight) {
        if (entries.any { it.id == highlight }) {
            expanded = true
            focus = highlight
        }
    }
    Column {
        ToolGroupHeader(entries, active, sweep, expanded, leaf = false) {
            if (!expanded) {
                // Explicitly reopening a collapsed group starts at the summary,
                // unlike the automatic handoff from a single open reader.
                focus = ""
                firstExpanded.value = false
            }
            expanded = !expanded
        }
        TranscriptDetails(expanded, pin) {
            Column(Modifier.padding(start = 11.dp)) {
                val hit = entries.firstOrNull { it.id == focus }
                if (hit != null) {
                    key(hit.id) { ToolEntry(hit, connected, true, onSubagent, pin, inDetails = true) }
                    LinkButton(
                        onClick = {
                            pin(true)
                            focus = ""
                        }
                    ) {
                        Text(ui("从头查看整组操作"))
                    }
                } else {
                    entries.take(visible).forEach { e ->
                        if (startedSingle && e.id == group) firstReader()
                        else key(e.id) { ToolEntry(e, connected, false, onSubagent, pin, inDetails = true) }
                    }
                    if (entries.size > visible)
                        LinkButton(
                            onClick = {
                                pin(true)
                                visible += 24
                            }
                        ) {
                            Text(ui("再显示 ") + minOf(24, entries.size - visible) + ui(" 项"))
                        }
                }
            }
        }
    }
}

@Composable
private fun ToolGroupHeader(
    entries: List<Entry>,
    active: Entry?,
    sweep: ActivityCycle?,
    expanded: Boolean,
    leaf: Boolean,
    open: () -> Unit,
) {
    val detail = if (active == null) "" else {
        val kind = toolKind(active)
        (ui("正在") + kind.label + " " + toolSubject(active, kind)).trimEnd()
    }
    StreamDisclosure(
        I.Build,
        remember(entries) { toolSummary(entries) },
        expanded,
        open,
        detail = detail,
        // Leave a blank line during handoff rather than moving the transcript twice.
        reserveDetail = active == null && sweep != null,
        sweep = sweep,
        running = active != null && sweep != null,
        showChevron = false,
        leaf = leaf,
    ) {
        if (active != null && sweep == null) ToolStatus("running")
    }
}

@Composable
internal fun ToolEntry(
    row: Entry,
    connected: Boolean,
    highlighted: Boolean,
    onSubagent: ((Entry) -> Unit)?,
    pin: (settled: Boolean) -> Unit,
    inspector: ToolInspector? = null,
    inDetails: Boolean = false,
    groupSweep: ActivityCycle? = null,
    expandedState: MutableState<Boolean>? = null,
    onToggle: () -> Unit = {},
) {
    val expansion = if (inspector != null) null else {
        expandedState ?: rememberSaveable(row.id) { mutableStateOf(highlighted) }
    }
    val expanded = expansion?.value == true
    // Inspector search opens the matching id itself. Only inline rows need this effect.
    if (highlighted && expansion != null && !inDetails) LaunchedEffect(row.id) {
        expansion.value = true
    }
    val kind = remember(row) { toolKind(row) }
    val subject = remember(row) { toolSubject(row, kind) }
    val status = row.toolStatus
    val agent = kind == ToolKind.Agent
    val childStatus = if (agent) LocalSubagents.current?.launchStatus(row) else null
    // Sweep the launch itself until a child is known, then follow the child independently.
    val running = (childStatus ?: status) == "running"
    val sweep = if (inDetails || agent) {
        rememberToolSweep(running, connected && LocalMotion.current, bridge = false)
    } else groupSweep
    val launch =
        agent &&
            onSubagent != null &&
            connected &&
            status != "failed" &&
            status != "canceled"
    val inspecting = inDetails || expanded
    Column {
        StreamDisclosure(
            kind.icon(),
            if (kind == ToolKind.Command || subject.isEmpty()) kind.label else kind.label + "  " + subject,
            expanded,
            {
                if (launch) onSubagent(row)
                else if (inspector != null) inspector.open(listOf(row))
                else {
                    onToggle()
                    expansion?.let { it.value = !it.value }
                }
            },
            tint = if (launch) accent else muted,
            detail = if (kind == ToolKind.Command) subject else "",
            leaf = launch || inspector != null,
            sweep = sweep,
            running = childStatus == null && running && sweep != null,
            showChevron = inDetails || launch,
        ) {
            if (agent) {
                SubagentStatusIcon(childStatus.takeUnless { !connected && it == "running" })
            } else {
                if (inspecting && status == "canceled") Text(ui("已取消"), color = muted, fontSize = 12.sp)
                if (running && sweep == null) Text(ui("运行中"), color = muted, fontSize = 12.sp)
                val showStatus = if (running) sweep == null else inspecting
                if (showStatus) ToolStatus(status)
            }
        }
        if (inspector == null) TranscriptDetails(expanded && !launch, pin) {
            val chunks = remember(row.item) { toolDetails(row.item) }
            Column(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (chunks.isEmpty()) Hint(ui("此操作没有返回详情"))
                chunks.forEach { section ->
                    key(section.title) {
                        if (section.reader)
                            RichCodeBlock(
                                section.text,
                                language = if (section.diff) "diff" else "",
                                streaming = status == "running",
                                copyPending = false, // Tool output is readable as it arrives, even during execution.
                                fontSize = 15f,
                                title = section.title,
                                initialWrap = !section.diff && section.text.length <= 1024,
                                error = section.error,
                            )
                        else
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Hint(section.title)
                                TranscriptSelection(Modifier.weight(1f)) {
                                    Text(
                                        section.text,
                                        color = ink,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                    )
                                }
                            }
                    }
                }
            }
        }
    }
}

internal data class ToolSection(
    val title: String,
    val text: String,
    val diff: Boolean = false,
    val error: Boolean = false,
    val reader: Boolean = false,
)

private fun String.limitTo(n: Int) =
    if (length <= n) this else take(n).trimEnd { it.isHighSurrogate() } + ui("\n… 已截断")

// Render protocol values by meaning. Arbitrary MCP payloads may contain secrets and large blobs,
// so do not dump unknown maps or log them. Display the provider's human-readable result only.
internal fun toolDetails(item: Json): List<ToolSection> = buildList {
    val d = item.obj("detail")
    fun section(
        title: String,
        body: String,
        diff: Boolean = false,
        error: Boolean = false,
        reader: Boolean = false,
    ) {
        if (body.isBlank()) return
        val text = body.limitTo(24000)
        val bounded =
            if (text.count { it == '\n' } >= 700)
                text.lineSequence().take(700).joinToString("\n") + ui("\n… 仅显示前 700 行")
            else text
        // Keep short metadata compact. Choose a reader from the protocol, never a localized label.
        val inspect = reader || diff || error || bounded.length > 180 || '\n' in bounded || '\r' in bounded
        add(ToolSection(title, bounded, diff, error, inspect))
    }
    fun describe(value: Any?): String =
        when (value) {
            is Json ->
                value
                    .str("message", value.str("text", value.str("description")))
                    .takeIf { !it.startsWith("{") }
                    .orEmpty()
            is org.json.JSONArray ->
                value.objects().take(20).joinToString("\n") { it.str("text").take(2000) }
            is String -> value
            is Number,
            is Boolean -> value.toString()
            else -> ""
        }
    when (d.str("type")) {
        "shell" -> {
            section(ui("目录"), d.str("cwd"))
            section(ui("命令"), d.str("command"), reader = true)
            section(ui("输出"), d.str("output"), reader = true)
            section(ui("退出码"), d.str("exitCode"))
        }
        "read",
        "write",
        "edit" -> {
            section(ui("文件"), d.str("filePath", d.str("path")))
            if (!d.isNull("offset")) section(ui("起始行"), d.str("offset"))
            if (!d.isNull("limit")) section(ui("行数上限"), d.str("limit"))
            section(ui("内容"), d.str("content"), reader = true)
            val diff = d.str("unifiedDiff")
            if (diff.isNotEmpty()) section(ui("代码变更"), diff, true)
            else if (!d.isNull("oldString") || !d.isNull("newString")) {
                fun block(k: String, prefix: String): String {
                    val source = d.optString(k, "")
                    if (source.isEmpty()) return ""
                    return source.limitTo(11000).lineSequence().joinToString("\n") { prefix + it }
                }
                section(
                    ui("替换片段"),
                    listOf(block("oldString", "- "), block("newString", "+ "))
                        .filter { it.isNotEmpty() }
                        .joinToString("\n"),
                    true,
                )
            }
        }
        "search" -> {
            section(ui("搜索"), d.str("query"))
            val count = buildList {
                if (!d.isNull("numFiles")) add(displayQuantity(d.str("numFiles")) + ui(" 个文件"))
                if (!d.isNull("numMatches")) add(displayQuantity(d.str("numMatches")) + ui(" 处匹配"))
                if (!d.isNull("durationMs")) add(displayQuantity(d.str("durationMs")) + " ms")
                else if (!d.isNull("durationSeconds")) add(displayQuantity(d.str("durationSeconds")) + ui(" 秒"))
            }
            section(ui("统计"), count.joinToString(ui("，")))
            section(ui("匹配文件"), d.values("filePaths").take(80).joinToString("\n"))
            section(ui("结果"), d.str("content"))
            section(
                ui("网页"),
                d.rows("webResults").take(30).joinToString("\n\n") {
                    it.str("title") + "\n" + it.str("url")
                },
            )
            if (d.optBoolean("truncated")) section(ui("范围"), ui("主机仅返回了部分结果"))
        }
        "fetch" -> {
            section(ui("地址"), d.str("url"))
            section(ui("结果"), d.str("result"))
            section("HTTP", d.str("code"))
        }
        "worktree_setup" -> {
            section(ui("工作树"), d.str("worktreePath"))
            section(ui("分支"), d.str("branchName"))
            section(ui("命令"), d.rows("commands").take(100).joinToString("\n") { it.str("command") }, reader = true)
            section(ui("日志"), d.str("log"), reader = true)
        }
        "sub_agent" -> {
            section(ui("任务"), d.str("description"))
            section(ui("角色"), d.str("subAgentType"))
            section(ui("子会话"), d.str("childSessionId"))
        }
        "plan",
        "plain_text" -> section(d.str("label", ui("详情")), d.str("text"))
        else -> {
            section(ui("工具"), item.str("name"))
            section(ui("输入"), describe(d.opt("input")))
            section(ui("输出"), describe(d.opt("output")), reader = true)
        }
    }
    if (item.str("status") == "failed") {
        val reason = describe(item.opt("error"))
        val output = if (d.str("type") == "shell") d.str("output") else ""
        // Shell providers often supply stderr only in output, with no separate error.
        if (reason.isNotBlank() && reason.trim() != output.trim())
            section(ui("失败原因"), reason, error = true)
        else if (reason.isBlank() && output.isBlank())
            section(ui("失败原因"), ui("主机未提供错误说明"), error = true)
    }
}
