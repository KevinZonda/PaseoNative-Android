package com.kevinzonda.paseo

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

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
            else -> ToolKind.Other
        }

private fun toolSubject(row: Entry, kind: ToolKind): String {
    val d = row.item.obj("detail")
    return when (kind) {
            ToolKind.Command -> d.str("command")
            ToolKind.Read,
            ToolKind.Write,
            ToolKind.Edit ->
                d.str("filePath", d.str("path")).replace('\\', '/').substringAfterLast('/')
            ToolKind.Search -> d.str("query")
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

internal fun toolSummary(tools: List<Entry>): String {
    if (tools.isEmpty()) return ""
    val count = tools.groupingBy(::toolKind).eachCount()
    return buildList {
            fun n(kind: ToolKind) = count[kind] ?: 0
            val commands = n(ToolKind.Command)
            val reads = n(ToolKind.Read)
            val writes = n(ToolKind.Write) + n(ToolKind.Edit)
            val searches = n(ToolKind.Search) + n(ToolKind.Fetch)
            val other = tools.size - commands - reads - writes - searches
            if (commands > 0) add(ui("{0} 条命令", commands))
            if (reads > 0) add(ui("{0} 次读取", reads))
            if (writes > 0) add(ui("{0} 次修改", writes))
            if (searches > 0) add(ui("{0} 次检索", searches))
            if (other > 0) add(ui("{0} 次其他操作", other))
        }
        .joinToString(" · ")
}

@Composable
private fun Modifier.commandShimmer(text: String, detail: String): Modifier {
    // Match Paseo's label speed and 30 steps per second, including its short-label adjustment.
    val length = text.trim().length + detail.trim().length
    val baseMs = if (length <= 12) 1000 else 1250
    val durationMs = (baseMs + length * 8).coerceAtMost(2300)
    val steps = (durationMs * 30f / 1000).roundToInt()
    val phase = rememberInfiniteTransition(label = "Command").animateValue(
        0, steps, Int.VectorConverter,
        infiniteRepeatable(tween((steps * 1000f / 30).roundToInt(), easing = LinearEasing)),
        label = "Command sweep",
    )
    val peak = ink
    // Only the two text lines form the mask. Keep the gradient cached and read phase at draw time.
    return wrapContentWidth(Alignment.Start)
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val width = (size.width * .28f).coerceIn(32.dp.toPx(), 120.dp.toPx())
            val edge = peak.copy(alpha = 0f)
            val brush = Brush.horizontalGradient(listOf(edge, peak, edge), endX = width)
            val band = Size(width, size.height)
            onDrawWithContent {
                drawContent()
                val x = (size.width + 2 * width) * phase.value / steps - width
                translate(left = x) {
                    drawRect(brush, size = band, blendMode = BlendMode.SrcAtop)
                }
            }
        }
}

@Composable
private fun ToolStatus(status: String, connected: Boolean) {
    when (status) {
        "running" ->
            if (!connected) Icon(I.CloudOff, ui("断线前运行中"), Modifier.size(15.dp), tint = muted)
            else if (LocalMotion.current)
                Spinner(
                    Modifier.size(14.dp).semantics { contentDescription = ui("运行中") },
                    strokeWidth = 1.8.dp,
                    color = accent,
                )
            else Icon(I.Schedule, ui("运行中"), Modifier.size(15.dp), tint = accent)
        "failed" -> Icon(I.ErrorOutline, ui("失败"), Modifier.size(16.dp), tint = palette.error)
        "canceled" -> Icon(I.Block, ui("已取消"), Modifier.size(15.dp), tint = muted)
        "completed" -> Icon(I.Check, ui("完成"), Modifier.size(15.dp), tint = green)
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
    leaf: Boolean = false,
    shimmer: Boolean = false,
    end: @Composable () -> Unit = {},
) {
    val angle by
        animateFloatAsState(
            if (expanded && !leaf) 90f else 0f,
            tween(if (LocalMotion.current) 170 else 0),
            label = ui("工具详情"),
        )
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 42.dp)
            .semantics {
                if (!leaf) {
                    val disclosure = if (expanded) ui("已展开") else ui("已收起")
                    stateDescription = if (shimmer) ui("运行中") + " · " + disclosure else disclosure
                }
            }
            .clickable(onClick = click)
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = tint)
        val labels = Modifier.weight(1f)
        Column(if (shimmer) labels.commandShimmer(text, detail) else labels) {
            Text(
                text,
                color = tint,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotBlank())
                Text(
                    detail,
                    color = muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        end()
        Icon(I.ChevronRight, null, Modifier.size(17.dp).rotate(angle), tint = muted)
    }
}

@Composable
internal fun StreamToolGroup(
    entries: List<Entry>,
    connected: Boolean,
    highlight: String,
    onSubagent: ((Entry) -> Unit)?,
    pin: () -> Unit,
) {
    if (entries.size == 1) {
        ToolEntry(entries.first(), connected, entries.first().id == highlight, onSubagent, pin)
        return
    }
    val group = entries.first().id
    var expanded by rememberSaveable(group) { mutableStateOf(false) }
    var shown by remember(group) { mutableStateOf(expanded) }
    val opacity = remember(group) { Animatable(if (expanded) 1f else 0f) }
    val motion = LocalMotion.current
    val anchor by rememberUpdatedState(pin)
    LaunchedEffect(expanded, motion) {
        if (expanded) shown = true
        if (!shown) return@LaunchedEffect
        opacity.animateTo(if (expanded) 1f else 0f, tween(if (motion) 150 else 0))
        if (!expanded) {
            anchor()
            shown = false
        }
    }
    var visible by rememberSaveable(group) { mutableIntStateOf(24) }
    // A search hit inside a collapsed group opens the right child, even when it was beyond
    // the display limit. Only the matching row appears first for precise search positioning.
    var focus by rememberSaveable(group) { mutableStateOf("") }
    LaunchedEffect(highlight) {
        if (highlight.isNotEmpty() && entries.any { it.id == highlight }) {
            expanded = true
            focus = highlight
        }
    }
    val active = entries.lastOrNull { it.toolStatus == "running" }
    val shimmer = active != null && connected && motion &&
        entries.any { it.toolStatus == "running" && toolKind(it) == ToolKind.Command }
    val failures = entries.count { it.toolStatus == "failed" }
    val canceled = entries.count { it.toolStatus == "canceled" }
    val detail = buildList {
        if (failures > 0) add(ui("{0} 项失败", failures))
        if (canceled > 0) add(ui("{0} 项取消", canceled))
        if (active != null) {
            val kind = toolKind(active)
            add((if (connected) ui("正在") else ui("断线前正在")) + kind.label + " " + toolSubject(active, kind))
        }
    }
        .joinToString(" · ")
    Column {
        StreamDisclosure(
            I.Build,
            remember(entries) { toolSummary(entries) },
            expanded,
            {
                if (!shown) pin()
                if (!expanded) focus = ""
                expanded = !expanded
            },
            detail = detail,
            tint = if (failures > 0) palette.error else muted,
            shimmer = shimmer,
        ) {
            if (active != null && !shimmer) ToolStatus("running", connected)
            else if (failures > 0) ToolStatus("failed", connected)
        }
        // Insert immediately in the same remeasure as pin(). Only delay removal for fade-out.
        if (expanded || shown) {
            Column(Modifier.padding(start = 11.dp).graphicsLayer { alpha = opacity.value }) {
                val hit = entries.firstOrNull { it.id == focus }
                if (hit != null) {
                    key(hit.id) { ToolEntry(hit, connected, true, onSubagent, pin) }
                    LinkButton(
                        onClick = {
                            pin()
                            focus = ""
                        }
                    ) {
                        Text(ui("从头查看整组操作"))
                    }
                } else {
                    entries.take(visible).forEach { e ->
                        key(e.id) { ToolEntry(e, connected, false, onSubagent, pin) }
                    }
                    if (entries.size > visible)
                        LinkButton(
                            onClick = {
                                pin()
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
private fun ToolEntry(
    row: Entry,
    connected: Boolean,
    highlighted: Boolean,
    onSubagent: ((Entry) -> Unit)?,
    pin: () -> Unit,
) {
    var expanded by rememberSaveable(row.id) { mutableStateOf(highlighted) }
    LaunchedEffect(highlighted) { if (highlighted) expanded = true }
    val kind = toolKind(row)
    val subject = toolSubject(row, kind)
    val status = row.toolStatus
    val shimmer = kind == ToolKind.Command && status == "running" && connected && LocalMotion.current
    val launch =
        kind == ToolKind.Agent &&
            onSubagent != null &&
            connected &&
            status != "failed" &&
            status != "canceled"
    val label =
        when {
            status == "failed" -> ui("失败")
            status == "canceled" -> ui("已取消")
            status == "running" && !connected -> ui("断线前运行中")
            kind == ToolKind.Agent && status == "completed" -> ui("已启动")
            status == "running" && !shimmer -> ui("运行中")
            else -> ""
        }
    Column {
        StreamDisclosure(
            kind.icon(),
            if (kind == ToolKind.Command) kind.label
            else listOf(kind.label, subject).filter { it.isNotEmpty() }.joinToString("  "),
            expanded,
            {
                if (launch) onSubagent(row)
                else {
                    pin()
                    expanded = !expanded
                }
            },
            tint =
                when {
                    status == "failed" -> palette.error
                    launch -> accent
                    else -> muted
                },
            detail = if (kind == ToolKind.Command) subject else "",
            leaf = launch,
            shimmer = shimmer,
        ) {
            if (label.isNotEmpty()) Text(label, color = muted, fontSize = 12.sp)
            if (!shimmer) ToolStatus(status, connected)
        }
        if (expanded && !launch) {
            val chunks = remember(row.item) { toolDetails(row.item) }
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        palette.surfaceVariant.copy(alpha = .46f),
                        RoundedCornerShape(14.dp),
                    )
                    .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (chunks.isEmpty()) Hint(ui("此操作没有返回详情"))
                chunks.forEach { section ->
                    Column {
                        Hint(section.title)
                        val text = section.text
                        TranscriptSelection {
                            if (section.diff) DiffText(text)
                            else
                                Text(
                                    text,
                                    color = if (section.error) palette.error else ink,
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

internal data class ToolSection(
    val title: String,
    val text: String,
    val diff: Boolean = false,
    val error: Boolean = false,
)

private fun String.limitTo(n: Int) = if (length <= n) this else take(n) + ui("\n… 已截断")

// Render protocol values by meaning. Arbitrary MCP payloads may contain secrets and large blobs,
// so do not dump unknown maps or log them. Display the provider's human-readable result only.
internal fun toolDetails(item: Json): List<ToolSection> = buildList {
    val d = item.obj("detail")
    fun section(title: String, body: String, diff: Boolean = false, error: Boolean = false) {
        if (body.isBlank()) return
        val text = body.limitTo(24000)
        val bounded =
            if (text.count { it == '\n' } >= 700)
                text.lineSequence().take(700).joinToString("\n") + ui("\n… 仅显示前 700 行")
            else text
        add(ToolSection(title, bounded, diff, error))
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
            section(ui("命令"), d.str("command"))
            section(ui("输出"), d.str("output"))
            section(ui("退出码"), d.str("exitCode"))
        }
        "read",
        "write",
        "edit" -> {
            section(ui("文件"), d.str("filePath", d.str("path")))
            if (!d.isNull("offset")) section(ui("起始行"), d.str("offset"))
            if (!d.isNull("limit")) section(ui("行数上限"), d.str("limit"))
            section(ui("内容"), d.str("content"))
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
                if (!d.isNull("numFiles")) add(d.str("numFiles") + ui(" 个文件"))
                if (!d.isNull("numMatches")) add(d.str("numMatches") + ui(" 处匹配"))
                if (!d.isNull("durationMs")) add(d.str("durationMs") + " ms")
                else if (!d.isNull("durationSeconds")) add(d.str("durationSeconds") + ui(" 秒"))
            }
            section(ui("统计"), count.joinToString(" · "))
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
            section(ui("命令"), d.rows("commands").take(100).joinToString("\n") { it.str("command") })
            section(ui("日志"), d.str("log"))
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
            section(ui("输出"), describe(d.opt("output")))
        }
    }
    if (item.str("status") == "failed")
        section(ui("失败原因"), describe(item.opt("error")).ifBlank { ui("主机未提供错误说明") }, error = true)
}

@Composable
private fun DiffText(text: String) {
    val base = ink
    val add = green
    val del = palette.error
    val hunk = muted
    val lines =
        remember(text, base, add, del, hunk) {
            buildAnnotatedString {
                text.lineSequence().forEach { line ->
                    val tint =
                        when (line.firstOrNull()) {
                            '+' -> add
                            '-' -> del
                            '@' -> hunk
                            else -> base
                        }
                    withStyle(
                        SpanStyle(
                            color = tint,
                            background =
                                if (tint == base) Color.Transparent else tint.copy(alpha = .08f),
                        )
                    ) {
                        append(line.limitTo(1600))
                        append("\n")
                    }
                }
            }
        }
    Text(
        lines,
        Modifier.keepPanelStill().horizontalScroll(rememberScrollState()),
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    )
}
