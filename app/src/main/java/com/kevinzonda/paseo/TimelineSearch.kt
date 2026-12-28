package com.kevinzonda.paseo

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

internal data class TimelineHit(
    val seq: Long,
    val user: Boolean,
    val text: String,
    val time: String = "",
    val rowId: String? = null,
)

internal data class TimelineMatches(
    val hits: List<TimelineHit> = emptyList(),
    val next: Long? = null,
) {
    fun append(page: Json, agent: String, epoch: String, query: String): TimelineMatches {
        require(page.str("agentId") == agent && epoch.isNotBlank() && page.str("epoch") == epoch)
        val outline = query.isEmpty()
        val rows = page.getJSONArray(if (outline) "prompts" else "locations").objects()
        val additional = rows.mapNotNull { row ->
            val seq = row.optLong("seq", -1)
            if (seq < 0) return@mapNotNull null
            if (outline) TimelineHit(seq, true, row.str("preview"), row.str("timestamp"))
            else {
                val role = row.str("role")
                if (role != "user" && role != "assistant") return@mapNotNull null
                TimelineHit(seq, role == "user", "")
            }
        }
        val cursor = page.optLong("nextCursor", -1).takeIf { !outline && it > (next ?: -1L) }
        return TimelineMatches((hits + additional).distinctBy { it.seq }, cursor)
    }

    // The host searches rendered Markdown, which can match across inline formatting. Retain
    // those locations alongside local text and tool matches as older pages arrive.
    fun visible(entries: List<Entry>, query: String): List<TimelineHit> {
        val remote = hits.associateByTo(linkedMapOf()) { it.seq }
        val pattern = matchPattern(query)
        val local = entries.mapNotNull { entry ->
            val location = remote.remove(entry.seqEnd) ?: remote.remove(entry.seq)
            val preview = entry.matchPreview(query, pattern)
                ?: if (entry.type == "assistant_message" && location?.user == false) entry.text
                else return@mapNotNull null
            TimelineHit(
                entry.seq,
                entry.type == "user_message",
                preview.ifBlank { entry.item.str("name", entry.type) },
                rowId = entry.id,
            )
        }
        return (remote.values + local).sortedBy { it.seq }
    }
}

private fun matchPattern(query: String): Regex? {
    if (query.none { it.isWhitespace() }) return null
    val parts = query.split(Regex("\\s+"))
    return Regex(parts.joinToString("\\s+") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
}

private fun Entry.matchPreview(query: String, pattern: Regex? = matchPattern(query)): String? {
    if (query.isEmpty()) return text.takeIf { type == "user_message" }
    fun matches(value: String) = pattern?.containsMatchIn(value) ?: value.contains(query, ignoreCase = true)
    if (matches(text)) return text
    if (type == "tool_call") {
        // Search what the reader shows, never serialize opaque MCP input or output.
        val detail = item.obj("detail")
        val kind = toolKind(this)
        val subject = toolSubject(this, kind)
        if (matches(subject)) return subject
        fun match(value: String): String? {
            val shown = value.take(24000)
            val start = if (pattern != null) pattern.find(shown)?.range?.first ?: return null
                else shown.indexOf(query, ignoreCase = true)
            if (start < 0) return null
            val from = (start - 32).coerceAtLeast(0)
            return (if (from > 0) "…" else "") + shown.substring(from, (from + 160).coerceAtMost(shown.length))
        }
        when (kind) {
            ToolKind.Command -> (match(detail.str("command")) ?: match(detail.str("cwd")))?.let { return it }
            ToolKind.Read, ToolKind.Write, ToolKind.Edit -> {
                val path = detail.str("filePath", detail.str("path"))
                (match(path) ?: match(path.replace('\\', '/')))?.let { return it }
            }
            ToolKind.Setup -> match(detail.str("worktreePath"))?.let { return it }
            else -> Unit
        }
    }
    return item.str("name").takeIf(::matches)
}

// Transfer only the matching span, never the search field contents, to the chat.
internal fun Entry.reasoningMatch(query: String): IntRange? {
    if (type != "reasoning" || query.isBlank()) return null
    val pattern = matchPattern(query)
    if (pattern != null) return pattern.find(text)?.range
    val start = text.indexOf(query, ignoreCase = true)
    return if (start < 0) null else start until start + query.length
}

internal suspend fun Daemon.searchTimeline(agent: String, query: String, cursor: Long?): Json {
    val request = json("agentId" to agent)
    return if (query.isEmpty()) rpc("agent.timeline.list_prompts.request", request)
    else {
        request.put("query", query)
        if (cursor != null) request.put("cursor", cursor)
        rpc("agent.timeline.search.request", request)
    }
}

@Composable
fun Search(m: PaseoModel) {
    val agent = m.agentId
    val host = m.active?.uid
    val client = m.daemon?.takeIf { m.info.workspaceAllows("workspace.read") }
    val epoch = m.timelineEpoch
    var input by rememberSaveable(host, agent) { mutableStateOf("") }
    val query = input.trim()
    Screen(m, ui("查找消息")) {
        SearchField(input, ui("搜索正文或工具调用")) { input = it }
        key(host, agent, client, epoch, m.timelineRevision, query, m.loading) {
            var result by remember { mutableStateOf(TimelineMatches()) }
            var cursor by remember { mutableStateOf<Long?>(null) }
            var busy by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            var retry by remember { mutableIntStateOf(0) }
            var target by remember { mutableStateOf<TimelineHit?>(null) }
            LaunchedEffect(cursor, retry) {
                if (client == null || m.loading || agent.isBlank() || epoch.isBlank()) return@LaunchedEffect
                if (query.isNotEmpty() && cursor == null) delay(250)
                busy = true
                failed = false
                try {
                    val page = client.searchTimeline(agent, query, cursor)
                    result = result.append(page, agent, epoch, query)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Older hosts may not implement search. Keep local results navigable.
                    failed = true
                } finally {
                    busy = false
                }
            }
            // Use normal projected pages so the chat retains a continuous history on both sides
            // of the jump. Changing query, host, conversation or target stops further requests.
            LaunchedEffect(target) {
                val hit = target ?: return@LaunchedEffect
                while (m.page == Page.Search && m.agentId == agent && m.active?.uid == host &&
                    m.timelineEpoch == epoch) {
                    val entry = m.entries.firstOrNull {
                        if (hit.rowId != null) it.id == hit.rowId else it.seq == hit.seq || it.seqEnd == hit.seq
                    }
                    if (entry != null) {
                        if (entry.matchPreview(query) != null || (!hit.user && entry.type == "assistant_message")) {
                            m.jumpMatch = entry.reasoningMatch(query)
                            m.jumpTo = entry.id
                            m.navigate(Page.Chat)
                            return@LaunchedEffect
                        }
                        break
                    }
                    val before = m.timelineBefore ?: break
                    if (hit.seq >= before || m.loading || client == null || m.daemon !== client) break
                    m.more()
                    snapshotFlow { m.paging }.first { !it }
                    if ((m.timelineBefore ?: -1L) >= before) break
                }
                target = null
                if (m.page == Page.Search) m.error = ui("无法定位这条消息，请重新搜索")
            }

            val matches = remember(result, m.entries) { result.visible(m.entries, query) }
            if (busy) BusyLine(Modifier.fillMaxWidth())
            if (target != null) Line(I.Close, ui("正在定位消息，点按取消")) { target = null }
            LazyColumn(Modifier.padding(horizontal = 12.dp)) {
                item {
                    Section(if (query.isEmpty()) ui("对话提纲") else ui("匹配 ") + displayCount(matches.size) + ui(" 条"))
                }
                if (failed) item {
                    Line(I.Refresh, ui("未能搜索完整历史，点按重试")) { retry++ }
                }
                if (m.older && client != null && target == null)
                    item { Line(I.History, if (m.paging) ui("加载中…") else ui("加载更早的消息")) { m.more() } }
                items(matches, key = { it.rowId ?: "remote:${it.seq}" }) { hit ->
                    val label = hit.text.ifBlank {
                        if (hit.user) ui("用户消息 #{0}", displayCount(hit.seq))
                        else ui("助手消息 #{0}", displayCount(hit.seq))
                    }
                    Line(
                        if (hit.user) I.PersonOutline else I.AutoAwesome,
                        label,
                        if (hit.text.isBlank()) query else if (hit.time.isEmpty()) "" else stamp(hit.time),
                    ) { target = hit }
                }
                if (!busy && !failed && result.next != null) item {
                    Line(I.ExpandMore, ui("加载更多匹配结果")) { cursor = result.next }
                }
            }
        }
    }
}
