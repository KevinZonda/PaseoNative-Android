package com.kevinzonda.paseo

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Both transcripts use reverseLayout, so a growing item normally pushes its header upward. Capture
 * the same parent item for nested rows. Compensate just once on its next size change, including a
 * delayed fade-out, and never compete with a manual drag.
 */
@Composable
private fun rememberPinHeader(list: LazyListState?, id: String): () -> Unit {
    val scope = rememberCoroutineScope()
    return remember(list, id) {
        var pending: Job? = null
        val pin: () -> Unit = pin@{
            pending?.cancel()
            if (list == null || list.isScrollInProgress) return@pin
            fun item() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
            val before = item() ?: return@pin
            pending = scope.launch {
                val after =
                    withTimeoutOrNull(500) {
                        snapshotFlow { item() }.first { it == null || it.size != before.size }
                    } ?: return@launch
                if (!list.isScrollInProgress) {
                    val delta = after.offset + after.size - before.offset - before.size
                    if (delta != 0) list.scrollBy(delta.toFloat())
                }
            }
        }
        pin
    }
}

@Composable
fun Message(m: PaseoModel, row: Entry) {
    StreamMessage(m, StreamRow(listOf(row)))
}

// Reverse-layout keeps the bottom edge fixed when a reply grows. While the reader is
// partway through that reply, compensate for appended lines. Never compete with a drag.
@Composable
private fun KeepReadingPosition(list: LazyListState, id: String) {
    LaunchedEffect(list, id) {
        var previous = 0
        snapshotFlow {
            if (list.isScrollInProgress || list.firstVisibleItemScrollOffset <= 0) 0
            else list.layoutInfo.visibleItemsInfo.firstOrNull {
                it.key == id && it.index == list.firstVisibleItemIndex
            }?.size ?: 0
        }.collect { height ->
            val old = previous
            previous = height
            if (old > 0 && height > old && !list.isScrollInProgress) {
                list.scrollBy((height - old).toFloat())
            }
        }
    }
}

/**
 * Render either a primary conversation or a nested transcript. Never target the parent with child
 * actions. Read-only transcripts still support selection, inspect, and copying.
 */
@Composable
internal fun StreamMessage(
    m: PaseoModel,
    row: StreamRow,
    readOnly: Boolean = false,
    onSubagent: ((Entry) -> Unit)? = null,
    highlight: String = "",
    running: Boolean? = null,
    listState: LazyListState? = null,
) {
    val entry = row.entries.first()
    val item = entry.item
    val connected = m.daemon != null
    val mutable = connected && !readOnly
    val footer =
        row.footer?.takeUnless {
            it.latest &&
                it.status.isBlank() &&
                (it.hasRunning || (running ?: (!readOnly && m.agent?.busy == true)))
        }
    Column(Modifier.fillMaxWidth()) {
        when (row.type) {
            "user_message" -> UserBubble(m, entry, mutable)
            "assistant_message" -> key(m.active?.uid, m.agentId, entry.id) {
                val streaming = connected && row.footer?.latest == true &&
                    row.footer.status.isBlank() && (running ?: (!readOnly && m.agent?.busy == true))
                if (streaming && listState != null) KeepReadingPosition(listState, row.id)
                RichMarkdown(m, entry.text, m.font, entry.id, streaming)
            }
            "tool_call" ->
                StreamToolGroup(
                    row.entries,
                    connected,
                    highlight,
                    onSubagent,
                    rememberPinHeader(listState, row.id),
                )
            "todo" -> {
                item.rows("items").forEach { task ->
                    val done = task.optBoolean("completed") || task.str("status") == "completed"
                    val current = task.str("status") == "in_progress"
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            if (done) I.CheckCircle
                            else if (current) I.Schedule else I.RadioButtonUnchecked,
                            if (done) ui("已完成") else if (current) ui("进行中") else ui("待处理"),
                            Modifier.padding(top = 2.dp).size(17.dp),
                            tint = if (done) green else if (current) accent else muted,
                        )
                        Text(
                            task.str("text"),
                            color = if (current) ink else muted,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                        )
                    }
                }
            }
            "reasoning" -> {
                var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
                val pin = rememberPinHeader(listState, row.id)
                StreamDisclosure(
                    I.Psychology,
                    ui("思考过程"),
                    expanded,
                    {
                        pin()
                        expanded = !expanded
                    },
                )
                if (expanded)
                    SelectionContainer {
                        Text(
                            entry.text,
                            Modifier.padding(start = 13.dp),
                            color = muted,
                            fontSize = (m.font - 1).sp,
                            lineHeight = (m.font * 1.48f).sp,
                        )
                    }
            }
            "notification",
            "error" ->
                SelectionContainer {
                    Text(
                        item.str("message"),
                        color =
                            if (row.type == "error" || item.str("level") == "error") palette.error
                            else muted,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                }
            "compaction" -> CompactionMarker(
                row,
                active = connected && row.pendingCompaction &&
                    (running ?: (!readOnly && m.agent?.busy == true)),
            )
            "provider_switch" -> Hint(ui("已切换至 ") + item.str("toModel", item.str("toProvider")))
            "plugin" ->
                Hint(
                    item
                        .obj("data")
                        .str(
                            "title",
                            item.obj("data").str("message", ui("插件消息 · ") + item.str("pluginId")),
                        )
                )
            else -> Hint(entry.text.ifBlank { ui("有一条暂不支持的消息") })
        }
        if (row.type == "assistant_message" || footer != null) {
            val response = if (row.type == "assistant_message") entry else null
            ReplyActions(m, response, footer, mutable, readOnly)
        }
    }
}

@Composable
private fun UserBubble(m: PaseoModel, entry: Entry, mutable: Boolean) {
    val item = entry.item
    var rewind by remember(entry.id) { mutableStateOf(false) }
    val time = remember(entry) { streamTime(entry) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Column(
            Modifier.widthIn(max = 590.dp).fillMaxWidth(.9f),
            horizontalAlignment = Alignment.End,
        ) {
            Column(
                Modifier.background(
                        if (LocalDark.current) palette.onSurface.copy(alpha = .14f)
                        else palette.primaryContainer,
                        RoundedCornerShape(22.dp, 22.dp, 8.dp, 22.dp),
                    )
                    .padding(15.dp, 11.dp)
            ) {
                RichUploadedImages(m, item.rows("images"))
                UploadedDocuments(m, entry)
                if (entry.text.isNotEmpty())
                    SelectionContainer {
                        Text(
                            entry.text,
                            color = ink,
                            fontSize = m.font.sp,
                            lineHeight = (m.font * 1.54f).sp,
                        )
                    }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val author = item.obj("author").str("label")
            if (author.isNotBlank())
                Text(
                    author,
                    Modifier.weight(1f, false).padding(end = 5.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = muted,
                    fontSize = 12.sp,
                )
            if (time.isNotBlank()) Hint(time, Modifier.padding(end = 5.dp))
            if (
                mutable &&
                    item.str("messageId").isNotEmpty() &&
                    m.agent?.busy != true &&
                    m.agent?.obj("capabilities")?.optBoolean("supportsRewindConversation") == true
            ) {
                SmallAction(I.Restore, ui("回退到这条消息")) { rewind = true }
            }
            if (entry.text.isNotEmpty()) CopyText(entry.text)
        }
    }
    if (rewind && mutable)
        Confirm(ui("回退对话？"), ui("将移除此位置之后的对话，工作区文件保留。"), { rewind = false }, ui("回退")) {
            if (m.agent?.busy != true)
                m.agentAction(
                    "agent.rewind.request",
                    json("messageId" to item.str("messageId"), "mode" to "conversation"),
                )
        }
}

@Composable
private fun SmallAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = muted,
    click: () -> Unit,
) {
    Box(Modifier.size(37.dp).tactile(click), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(17.dp), tint = tint)
    }
}

@Composable
private fun CopyText(text: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1350)
            copied = false
        }
    }
    SmallAction(
        if (copied) I.Check else I.ContentCopy,
        if (copied) ui("已复制") else ui("复制消息"),
        if (copied) green else muted,
    ) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Paseo", text)))
            copied = true
        }
    }
}

internal fun streamStats(usage: Json?, metrics: List<Json>): List<Pair<String, String>> =
    buildList {
        if (usage != null) {
            listOf(
                    "inputTokens" to ui("输入 Token"),
                    "cachedInputTokens" to ui("命中缓存的 Token"),
                    "outputTokens" to ui("输出 Token"),
                    "contextWindowUsedTokens" to ui("上下文用量"),
                    "contextWindowMaxTokens" to ui("上下文容量"),
                )
                .forEach { (key, label) ->
                    val value = usage.optLong(key, -1)
                    if (value >= 0) add(label to value.toString())
                }
            if (!usage.isNull("totalCostUsd")) add(ui("费用（美元）") to usage.str("totalCostUsd"))
        }
        metrics.forEach { metric ->
            val label = metric.str("label")
            val value = metric.str("value")
            if (
                label.isNotBlank() &&
                    value.isNotBlank() &&
                    none { it.first == label && it.second == value }
            )
                add(label to value)
        }
    }

@Composable
private fun ReplyActions(
    m: PaseoModel,
    response: Entry?,
    footer: StreamFooter?,
    mutable: Boolean,
    readOnly: Boolean,
) {
    val agent = m.agent
    val featureFlags = m.info.obj("features")
    val fork = footer?.takeIf { mutable }?.forkArgs(featureFlags)
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val elapsed = remember(footer) { footer?.elapsedMillis?.let { streamDuration(it) } }
    val lastUsage =
        agent?.optJSONObject("lastUsage")?.takeIf {
            !readOnly &&
                agent.busy.not() &&
                footer?.latest == true &&
                footer.status !in setOf("turn_failed", "turn_canceled")
        }
    val usage = footer?.usage ?: lastUsage
    val stats = remember(footer, usage) { streamStats(usage, footer?.metrics.orEmpty()) }
    if (response == null && fork == null && stats.isEmpty() && elapsed == null) return
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (response != null && response.text.isNotEmpty()) CopyText(response.text)
        if (fork != null && agent != null)
            SmallAction(I.ForkRight, ui("从此处派生会话")) {
                if (!busy) {
                    busy = true
                    val uid = m.active?.uid
                    m.act {
                        try {
                            val result =
                                m.client()
                                    .rpc(
                                        "agent.fork_context.request",
                                        fork.put("agentId", agent.id),
                                    )
                            if (
                                m.page == Page.Chat && m.agentId == agent.id && m.active?.uid == uid
                            ) {
                                m.forkContext =
                                    result.optJSONObject("attachment") ?: error(ui("暂无可派生的历史"))
                                m.navigate(Page.NewChat)
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        if (stats.isNotEmpty()) SmallAction(I.BarChart, ui("查看用量")) { info = true }
        val label =
            when {
                busy -> ui("正在准备历史…")
                footer?.status == "turn_failed" -> ui("本轮失败")
                footer?.status == "turn_canceled" -> ui("已停止")
                elapsed != null -> ui("用时 {0}", elapsed)
                else -> ""
            }
        if (label.isNotEmpty())
            Text(
                label,
                Modifier.weight(1f).padding(start = 4.dp),
                color = muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
    }
    if (info)
        Sheet(ui("执行详情"), { info = false }) {
            if (elapsed != null) Line(I.Schedule, ui("用时"), elapsed)
            if (footer?.usage == null && lastUsage != null)
                Hint(ui("下方 Token 数据来自主机最近一次用量报告。"), Modifier.padding(16.dp))
            stats.forEach { (label, value) ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(label, Modifier.weight(1f), color = muted, fontSize = 14.sp)
                    Text(value, Modifier.weight(1f, false), fontSize = 14.sp)
                }
            }
        }
}
