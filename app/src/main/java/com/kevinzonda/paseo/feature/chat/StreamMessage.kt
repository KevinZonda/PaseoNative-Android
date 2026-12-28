package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.theme.LocalCouiTextStyle
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.forkAttachment
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.UploadedDocuments
import com.kevinzonda.paseo.feature.composer.UsageLine
import com.kevinzonda.paseo.feature.media.BlockCopyFormat
import com.kevinzonda.paseo.feature.media.CopyIcon
import com.kevinzonda.paseo.feature.media.RichMarkdown
import com.kevinzonda.paseo.feature.media.RichUploadedImages
import com.kevinzonda.paseo.feature.media.rememberBlockCopy
import com.kevinzonda.paseo.feature.tools.PluginTimelineRow
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.navigation.LocalWorkspaceLayout
import com.kevinzonda.paseo.navigation.chatColumn
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Give a growing reply or disclosure an anchor even when it is the oldest row.
internal val StreamRow.needsTopAnchor
    get() = type == "tool_call" || type == "reasoning" || type == "assistant_message"

// Both transcripts use reverseLayout. Anchor the item just above the changing row
// at its existing bottom edge. The next measure walks backwards through the NEW
// height, so no frame can draw with the old scroll offset and the new row size.
@Composable
internal fun rememberTranscriptPin(list: LazyListState, onPlaced: () -> Unit): (String, Boolean) -> Unit {
    val scope = rememberCoroutineScope()
    val placed by rememberUpdatedState(onPlaced)
    return remember(list) {
        pin@{ id: String, settled: Boolean ->
            if (list.isScrollInProgress) return@pin
            val info = list.layoutInfo
            val row = info.visibleItemsInfo.firstOrNull { it.key == id } ?: return@pin
            val above = row.index + 1
            if (above >= info.totalItemsCount) return@pin
            list.requestScrollToItem(above, -(row.offset + row.size + info.mainAxisItemSpacing))
            if (!settled) return@pin
            // A layout request doesn't report isScrollInProgress. Update follow mode
            // only once the temporary anchor has resolved to a real reading position.
            scope.launch {
                snapshotFlow { list.layoutInfo }.first { it !== info }
                if (!list.isScrollInProgress) placed()
            }
        }
    }
}

// Pin before each remeasure. A one-shot scroll request would hold the header for
// only the first frame of a size animation in a reverse-layout list.
@Composable
internal fun TranscriptDetails(
    expanded: Boolean,
    pin: (settled: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val motion = LocalMotion.current
    val anchor by rememberUpdatedState(pin)
    val target = if (expanded) 1f else 0f
    val reveal = remember { Animatable(target) }
    var mounted by remember { mutableStateOf(expanded) }
    LaunchedEffect(expanded, motion) {
        if (reveal.value != target) {
            mounted = true
            if (motion) {
                reveal.animateTo(target, tween(PaseoMotion.Resize)) { anchor(value == target) }
            } else {
                anchor(true)
                reveal.snapTo(target)
            }
        }
        mounted = expanded
    }
    if (mounted || expanded) {
        val window = LocalWindowInfo.current.containerSize.height
        Column(
            Modifier.clipToBounds().layout { measurable, constraints ->
                val body = measurable.measure(constraints)
                // A command may have hundreds of lines. Animate only the portion that
                // can reach the screen, then let the full output scroll normally.
                val visible = if (window > 0) minOf(body.height, window) else body.height
                val fraction = reveal.value
                val height = if (fraction >= 1f) body.height else (visible * fraction).roundToInt()
                layout(body.width, height) { body.placeRelative(0, 0) }
            }
        ) { content() }
    }
}

@Composable
fun Message(m: PaseoModel, row: Entry) {
    // Standalone replies have no surrounding turn from which to infer a fork boundary.
    if (row.type == "assistant_message")
        StreamMessage(m, streamRows(listOf(row)).single(), readOnly = true, running = m.agent?.busy)
    else StreamMessage(m, StreamRow(listOf(row)))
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
    reasoningHit: ReasoningHit? = null,
    running: Boolean? = null,
    listState: LazyListState? = null,
    pin: (String, Boolean) -> Unit = { _, _ -> },
    compact: Boolean = false,
    toggleTurn: (StreamRow) -> Unit = {},
) {
    val summary = row.turnSummary
    if (summary != null) {
        val label = toolSummary(summary.tools).ifBlank { ui("本轮过程") }
        StreamDisclosure(
            if (summary.expanded) I.ExpandLess else I.Layers,
            if (summary.partial) label + ui("，") + ui("部分记录") else label,
            summary.expanded,
            { toggleTurn(row) },
            showChevron = false,
            animateIcon = true,
        )
        return
    }
    val entry = row.entries.first()
    val item = entry.item
    val connected = m.daemon != null
    val active = running ?: (!readOnly && m.agent?.busy == true)
    val footer = row.settledFooter(active)
    Column(Modifier.fillMaxWidth().padding(start = if (row.nested) 12.dp else 0.dp)) {
        when (row.type) {
            "user_message" -> UserBubble(m, entry, !readOnly, compact)
            "assistant_message" -> key(m.active?.uid, m.agentId, entry.id) {
                // An interrupted stream still contains unfinished Markdown. Keep the same
                // projection and scroll anchor until the host actually settles the turn.
                val streaming = row.footer?.latest == true &&
                    row.footer.status.isBlank() && active
                val fade = streaming && connected && LocalMotion.current && LocalPageActive.current &&
                    listState != null && !listState.canScrollBackward && !listState.isScrollInProgress &&
                    !m.loading && m.restoreSpot == null && m.jumpTo.isEmpty()
                RichMarkdown(m, entry.text, m.font, entry.id, streaming, fadeMs = if (fade) m.streamFadeMs else 0) {
                    // A status row may still be first after a short scroll. Pin by reply
                    // key before remeasurement so both wrapping and unwrapping stay put.
                    if (listState?.canScrollBackward == true && m.restoreSpot == null && m.jumpTo.isEmpty())
                        pin(row.id, false)
                }
            }
            "tool_call" -> if (entry.isQuestionCall && entry.toolStatus == "completed" &&
                entry.item.obj("detail").str("text").isNotBlank()) {
                QuestionHistory(entry, row.answeredAsync, highlight) { settled -> pin(row.id, settled) }
            } else
                StreamToolGroup(
                    row.entries,
                    connected,
                    highlight,
                    onSubagent,
                    turnActive = active,
                ) { settled -> pin(row.id, settled) }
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
                val hit = reasoningHit?.takeIf { !it.dismissed && it.range.last < entry.text.length }
                StreamDisclosure(
                    I.Psychology,
                    ui("思考过程"),
                    expanded || hit != null,
                    {
                        expanded = !(expanded || hit != null)
                        hit?.dismissed = true
                    },
                )
                // Mount a search hit at its final height so the opening animation
                // cannot move the matching line out of view after positioning.
                key(reasoningHit) {
                    TranscriptDetails(expanded || hit != null, { pin(row.id, it) }) {
                        TranscriptSelection {
                            ReasoningText(entry.text, m.font, hit, listState)
                        }
                    }
                }
            }
            "notification",
            "error" ->
                TranscriptSelection {
                    Text(
                        item.str("message"),
                        color =
                            if (row.type == "error" || item.str("level") == "error") palette.error
                            else muted,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                }
            "compaction" -> CompositionLocalProvider(LocalMotion provides (connected && LocalMotion.current)) {
                CompactionMarker(row, active = row.pendingCompaction && active)
            }
            "provider_switch" -> Hint(ui("已切换至 ") + item.str("toModel", item.str("toProvider")))
            "plugin" -> PluginTimelineRow(item) { pin(row.id, it) }
            else -> Hint(entry.text.ifBlank { ui("有一条暂不支持的消息") })
        }
        if (footer != null && !compact) ReplyActions(m, footer, readOnly)
    }
}

// Owned by the current search jump. Recycling a lazy row must neither repeat the
// jump nor undo a manual collapse. Neither flag belongs in saved chat state.
internal class ReasoningHit(val range: IntRange) {
    var dismissed by mutableStateOf(false)
    var positioned = false
}

@Composable
private fun ReasoningText(text: String, font: Float, hit: ReasoningHit?, list: LazyListState?) {
    val modifier = Modifier.padding(start = 13.dp)
    if (hit == null) {
        Text(text, modifier, color = muted, fontSize = (font - 1).sp, lineHeight = (font * 1.48f).sp)
        return
    }
    val mark = SpanStyle(color = ink, background = accent.copy(alpha = .25f))
    val marked = remember(text, hit, mark) {
        buildAnnotatedString {
            append(text)
            addStyle(mark, hit.range.first, hit.range.last + 1)
        }
    }
    val requester = remember { BringIntoViewRequester() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        marked,
        modifier.bringIntoViewRequester(requester),
        LocalCouiTextStyle.current.merge(TextStyle(
            color = muted, fontSize = (font - 1).sp, lineHeight = (font * 1.48f).sp,
        )),
        onTextLayout = { layout = it },
    )
    LaunchedEffect(hit) {
        if (hit.positioned) return@LaunchedEffect
        val result = snapshotFlow { layout }.first { it != null } ?: return@LaunchedEffect
        val box = result.getBoundingBox(hit.range.first)
        // Reverse layout puts the composer at the before edge and the island at the after edge.
        val info = list?.layoutInfo
        hit.positioned = true
        requester.bringIntoView(box.copy(
            top = box.top - (info?.afterContentPadding ?: 0),
            bottom = box.bottom + (info?.beforeContentPadding ?: 0),
        ))
    }
}

@Composable
internal fun UserMessageBubble(compact: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val tablet = LocalWorkspaceLayout.current.split
    Column(
        Modifier.widthIn(max = if (tablet) 840.dp else 590.dp).fillMaxWidth(.9f),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            Modifier.background(
                    if (LocalDark.current) palette.onSurface.copy(alpha = .14f)
                    else palette.primaryContainer,
                    RoundedCornerShape(22.dp, 22.dp, 8.dp, 22.dp),
                )
                .padding(15.dp, if (compact) 3.dp else 11.dp)
        ) {
            content()
        }
    }
}

@Composable
internal fun UserMessageText(m: PaseoModel, text: String) {
    Text(text, color = ink, fontSize = m.font.sp, lineHeight = (m.font * 1.54f).sp)
}

@Composable
private fun UserBubble(m: PaseoModel, entry: Entry, mutable: Boolean, compact: Boolean) {
    val item = entry.item
    var rewind by remember(entry.id) { mutableStateOf(false) }
    val time = remember(entry) { streamTime(entry) }
    Column(Modifier.chatColumn().fillMaxWidth(), horizontalAlignment = Alignment.End) {
        UserMessageBubble(compact) {
            RichUploadedImages(m, item.rows("images"))
            UploadedDocuments(m, entry)
            if (entry.text.isNotBlank())
                TranscriptSelection { UserMessageText(m, entry.text) }
        }
        if (!compact) Row(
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
                SmallAction(I.Restore, ui("回退到这条消息")) {
                    if (m.daemon == null) m.error = ui("连接就绪后请重试") else rewind = true
                }
            }
            entry.userCopyText()?.let { CopyText(it, ui("复制消息")) }
        }
    }
    if (rewind && mutable)
        Confirm(ui("回退对话？"), ui("将移除此位置之后的对话，工作区文件保留。"), { rewind = false }, ui("回退")) {
            if (m.daemon == null) m.error = ui("连接就绪后请重试")
            else if (m.agent?.busy != true)
                m.rewindChat(item.str("messageId"))
        }
}

internal val ReplyActionHeight = 37.dp

@Composable
private fun SmallAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = muted,
    click: () -> Unit,
) {
    Box(Modifier.size(ReplyActionHeight).tactile(click), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(17.dp), tint = tint)
    }
}

@Composable
private fun CopyText(text: String, label: String) = key(text) {
    val copy = rememberBlockCopy(text)
    Box(
        Modifier.size(ReplyActionHeight)
            .semantics { contentDescription = if (copy.copied) ui("已复制") else label }
            .tactile { copy(BlockCopyFormat.Markdown) },
        contentAlignment = Alignment.Center,
    ) {
        CopyIcon(copy.copied, muted, 17.dp)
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
                    if (value >= 0) add(label to displayCount(value))
                }
            if (!usage.isNull("totalCostUsd")) add(ui("费用（美元）") to displayQuantity(usage.str("totalCostUsd")))
        }
        metrics.forEach { metric ->
            val label = metric.str("label")
            val value = metric.str("value")
            if (
                label.isNotBlank() &&
                    value.isNotBlank() &&
                    none { it.first == label && (it.second == value || it.second == displayQuantity(value)) }
            )
                add(label to value)
        }
    }

@Composable
private fun ReplyActions(
    m: PaseoModel,
    footer: StreamFooter,
    readOnly: Boolean,
) {
    val agent = m.agent
    val featureFlags = m.info.obj("features")
    val fork = footer.takeUnless { readOnly }?.forkArgs(featureFlags)
    // A prepend may reveal an earlier part of this same turn. Never leave the previous
    // clipboard payload clickable while rechecking the new Markdown on a worker.
    val copy = key(footer.responses) {
        produceState<Result<String?>?>(null) {
            value = Result.success(withContext(Dispatchers.Default) { footer.replyCopyText() })
        }.value
    }
    val response = copy?.getOrNull()
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val elapsed = remember(footer) { footer.elapsedMillis?.let { streamDuration(it) } }
    val lastUsage =
        agent?.optJSONObject("lastUsage")?.takeIf {
            !readOnly &&
                agent.busy.not() &&
                footer.latest &&
                footer.status !in setOf("turn_failed", "turn_canceled")
        }
    val usage = footer.usage ?: lastUsage
    val stats = remember(footer, usage) { streamStats(usage, footer.metrics) }
    if (response == null && fork == null && stats.isEmpty() && elapsed == null &&
        footer.status != "turn_failed" && footer.status != "turn_canceled"
    ) {
        if (copy == null && footer.responses.isNotEmpty()) Spacer(Modifier.height(ReplyActionHeight))
        return
    }
    Row(
        Modifier.chatColumn().fillMaxWidth().heightIn(min = ReplyActionHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (response != null) CopyText(response, ui("复制本轮回复"))
        if (fork != null && agent != null)
            SmallAction(I.ForkRight, ui("从此处派生会话")) {
                if (m.daemon == null) m.error = ui("连接就绪后请重试")
                else if (!busy) {
                    busy = true
                    val uid = m.active?.uid
                    m.act {
                        try {
                            val attachment = m.client().forkAttachment(agent.id, fork)
                            if (
                                m.page == Page.Chat && m.agentId == agent.id && m.active?.uid == uid
                            ) {
                                m.forkContext = attachment ?: error(ui("暂无可派生的历史"))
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
                footer.status == "turn_failed" -> ui("本轮失败")
                footer.status == "turn_canceled" -> ui("已停止")
                elapsed != null -> ui("用时 {0}", elapsed)
                else -> ""
            }
        if (label.isNotEmpty())
            Text(
                label,
                Modifier.weight(1f).padding(start = 4.dp),
                color = if (footer.status == "turn_failed") palette.error else muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
    }
    if (info)
        Sheet(ui("执行详情"), { info = false }) {
            if (elapsed != null) Line(I.Schedule, ui("用时"), elapsed)
            if (footer.usage == null && lastUsage != null)
                Hint(ui("下方 Token 数据来自主机最近一次用量报告。"), Modifier.padding(16.dp))
            stats.forEach { (label, value) ->
                UsageLine(label, value, Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
}
