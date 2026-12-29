package com.kevinzonda.paseo.feature.chat

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.composer.LocalMessage
import com.kevinzonda.paseo.feature.media.hasCopyableMarkdown
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Keep local presentation metadata separate from the daemon's item fields. History serializes
// item, so a cold offline start can restore timestamps, per-turn metrics and fork cursors too.
private const val STAMP = "_paseoStream"

private fun Json.shallowCopy() =
    Json().also { copy ->
        keys().forEach { key -> copy.put(key, get(key)) }
    }

internal fun streamItem(
    row: Json,
    timestamp: String = row.str("timestamp"),
    epoch: String = row.str("epoch"),
    seq: Long = row.optLong("seqEnd", row.optLong("seq", -1)),
): Json {
    val item = row.getJSONObject("item")
    val meta =
        json(
            "time" to timestamp.takeIf { it.isNotBlank() },
            "metrics" to row.optJSONArray("turnMetrics"),
            "epoch" to epoch.takeIf { it.isNotBlank() && seq >= 0 },
            "seq" to seq.takeIf { it >= 0 },
        )
    return item.shallowCopy().put(STAMP, meta)
}

/** Keep the newest boundary and timestamp, but retain a metric issued with an earlier delta. */
internal fun streamMergedItem(previous: Json, next: Json): Json {
    val meta = previous.optJSONObject(STAMP)?.shallowCopy() ?: Json()
    next.optJSONObject(STAMP)?.let { update ->
        update.keys().forEach { meta.put(it, update.get(it)) }
    }
    val merged = next.shallowCopy().put(STAMP, meta)
    if (next.str("type") == "assistant_message" && next.str("messageId").isEmpty()) {
        merged.put("messageId", previous.opt("messageId"))
    }
    return merged
}

private val triggers =
    setOf(
        "heartbeat",
        "agent_message",
        "agent_finished",
        "agent_errored",
        "agent_needs_permission",
        "agent_closed",
    )
private val Entry.trigger: Boolean
    get() =
        type == "user_message" ||
            type == "provider_switch" ||
            (type == "tool_call" && item.str("name") in triggers)

private val Entry.stamp
    get() = item.optJSONObject(STAMP)
internal val Entry.seqEnd
    get() = stamp?.optLong("seq", seq) ?: seq
private val Entry.at
    get() = stamp?.str("time").orEmpty()

// User steering starts a new visual turn. Autonomous triggers delivered inside an existing
// runtime turn only split it when the host omitted its canonical turn IDs.
private fun beginsTurn(before: Entry, next: Entry): Boolean =
    when {
        next.type == "user_message" -> true
        next.turn.isNotEmpty() && before.turn.isNotEmpty() -> next.turn != before.turn
        else -> next.trigger
    }

/**
 * Completion packets have no projected seq. Attach them to their actual turn, even when a different
 * turn has just started. Never mutate an already published Entry.
 */
internal fun streamTurnEvent(entries: MutableList<Entry>, event: Json, timestamp: String) {
    val status = event.str("type")
    if (status !in setOf("turn_completed", "turn_failed", "turn_canceled")) return
    val turn = event.str("turnId")
    val end = if (turn.isEmpty()) entries.lastIndex else entries.indexOfLast { it.turn == turn }
    if (end < 0) return
    var footer = -1
    for (i in end downTo 0) {
        val row = entries[i]
        if (i < end && beginsTurn(row, entries[i + 1])) break
        if (row.trigger) continue
        if (row.type == "assistant_message") {
            footer = i
            break
        }
        if (footer < 0 && row.type == "tool_call") footer = i
    }
    if (footer < 0) return
    val row = entries[footer]
    val meta = row.stamp?.shallowCopy() ?: Json()
    meta.put("status", status)
    if (timestamp.isNotBlank()) meta.put("ended", timestamp)
    event.optJSONObject("usage")?.let { meta.put("usage", it) }
    event.optJSONArray("metrics")?.takeIf { it.length() > 0 }?.let { meta.put("metrics", it) }
    entries[footer] = row.copy(item = row.item.shallowCopy().put(STAMP, meta))
}

internal data class StreamFooter(
    val entry: Entry,
    val start: String,
    val end: String,
    val latest: Boolean,
    val nextSeq: Long?,
    val hasRunning: Boolean,
    val responses: List<String>,
) {
    val status
        get() = entry.stamp?.str("status").orEmpty()

    val usage
        get() = entry.stamp?.optJSONObject("usage")

    val metrics
        get() = entry.stamp?.rows("metrics").orEmpty()

    val elapsedMillis: Long?
        get() {
            val first = parseTime(start) ?: return null
            val last = parseTime(end) ?: return null
            return (last - first).takeIf { it >= 0 }
        }

    // A tool may finish after the next turn starts. Forking past that boundary would include
    // a later prompt. Older hosts support a message ID, but never silently fall back to tail.
    fun forkArgs(features: Json): Json? {
        if (!features.optBoolean("agentForkContext", features.optBoolean("agentForkContextCursor")))
            return null
        val stamp = entry.stamp
        val seq = stamp?.optLong("seq", -1) ?: -1L
        val epoch = stamp?.str("epoch").orEmpty()
        if (nextSeq != null && seq >= nextSeq) return null
        val args = Json()
        if (features.optBoolean("agentForkContextCursor") && epoch.isNotEmpty() && seq >= 0) {
            args.put("boundaryCursor", json("epoch" to epoch, "seq" to seq))
        }
        if (entry.type == "assistant_message") {
            entry.item
                .str("messageId")
                .takeIf { it.isNotEmpty() }
                ?.let { args.put("boundaryMessageId", it) }
        }
        return args.takeIf { it.length() > 0 }
    }
}

// Agent status can advance before the batched timeline. For hosts without turn IDs,
// keep the last idle row settled until a new row arrives. Joining a legacy stream
// already in progress has no such boundary, so retain its live rendering.
internal fun Json.activeTurnMatches(tail: Entry?, idleTailId: String?): Boolean {
    if (tail == null) return false
    val active = optJSONObject("activeTurn")
    if (active == null && optBoolean("nextTurnPending")) return false
    val id = active?.str("turnId").orEmpty()
    return if (id.isNotEmpty() && tail.turn.isNotBlank()) id == tail.turn
    else tail.id != idleTailId
}

// Only the last visual row owns the turn actions. Old pages can lack completion events,
// while a terminal event for the latest turn can arrive before the agent becomes idle.
internal fun StreamRow.settledFooter(running: Boolean): StreamFooter? =
    footer?.takeUnless { it.latest && it.status.isBlank() && (it.hasRunning || running) }

// The native timeline is host-backed. A client-only placeholder has neither a sequence
// nor an acknowledged message ID. Legacy history may legitimately have just the sequence.
internal fun Entry.userCopyText(): String? {
    if (type != "user_message" || text.isBlank()) return null
    if (seq < 0 && item.str("messageId").isEmpty()) return null
    return text
}

// Called only for mounted, settled turns. Keep the Markdown source and its whitespace,
// including code indentation, but skip rows that rendered solely as media.
internal fun StreamFooter.replyCopyText(): String? {
    val parts = responses.filter { it.isNotBlank() && hasCopyableMarkdown(it) }
    return when (parts.size) {
        0 -> null
        1 -> parts.first()
        else -> parts.joinToString("\n\n")
    }
}

private fun parseTime(iso: String): Long? =
    if (iso.isEmpty()) null else runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()

internal fun StreamRow.compactionDuration(): Long? {
    if (entries.size != 2) return null
    val start = parseTime(entries.first().at) ?: return null
    val end = parseTime(entries.last().at) ?: return null
    return (end - start).takeIf { it >= 0 }
}

internal fun streamTime(entry: Entry, seconds: Boolean = false): String {
    val ms = parseTime(entry.at) ?: return ""
    val local = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val pattern = if (local.toLocalDate() == java.time.LocalDate.now()) "HH:mm" else "MM/dd HH:mm"
    return local.format(DateTimeFormatter.ofPattern(if (seconds) "$pattern:ss" else pattern))
}

internal fun streamDuration(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds < 1 -> ui("不足 1 秒")
        seconds < 60 -> ui("{0} 秒", seconds)
        seconds < 3600 -> ui("{0} 分 {1} 秒", seconds / 60, seconds % 60)
        else -> ui("{0} 小时 {1} 分", seconds / 3600, seconds / 60 % 60)
    }
}

internal data class TurnSummary(
    val key: String,
    val expanded: Boolean,
    val tools: List<Entry>,
    val partial: Boolean,
)

internal data class StreamRow(
    val entries: List<Entry>,
    val footer: StreamFooter? = null,
    val pendingCompaction: Boolean = false,
    val answeredAsync: Boolean = false,
    val turnSummary: TurnSummary? = null,
    val parentTurn: String? = null,
    val turnIndex: Int = 0,
    val localKey: String? = null,
    val localMessage: LocalMessage? = null,
) {
    val listKey get() = localKey?.let { "local:$it" } ?: id
    val nested get() = parentTurn != null

    val id
        get() = turnSummary?.let { "turn-summary:${it.key}" } ?: entries.first().id

    val type
        get() = if (turnSummary != null) "turn_summary" else entries.first().type

    // A grouped tool row and a standalone launch share the same visual rhythm.
    val isExecutionRow
        get() = turnSummary == null && entries.first().let { it.groupable || it.isLaunch }

    // A folded row owns its hidden anchors only until the real rows are mounted.
    fun containsId(id: String) =
        this.id == id || (turnSummary?.expanded != true && entries.any { it.id == id })
}

internal val Entry.toolStatus: String
    get() = when (val status = item.str("status")) {
        "executing" -> "running"
        else -> status
    }

internal val Entry.isLaunch: Boolean
    get() =
        type == "tool_call" &&
            (item.optJSONObject("detail")?.str("type") == "sub_agent" ||
                item.str("name") == "spawn_agent")
private val Entry.groupable: Boolean
    get() = type == "tool_call" && !trigger && !isLaunch && !isQuestionCall

private fun Entry.footerEnd(tail: Entry) = stamp?.str("ended").orEmpty().ifEmpty { tail.at }

private val Entry.isAsyncAnswer: Boolean
    get() = type == "user_message" && text.startsWith("Answers to your questions:\n\n")

/**
 * One projection per mounted conversation and display configuration. Timeline publishes
 * immutable snapshots, replacing entries on edits. Keep settled rows across appends and
 * busy/idle changes, but regroup the last turn so its footer and folding stay current.
 */
internal class StreamProjection(
    private val display: ChatDisplay,
    private val expandedTurns: Set<String>,
    private val hasOlder: Boolean,
    private val unfoldedCallIds: Set<String>,
) {
    private var previous = emptyList<Entry>()
    private var rows = emptyList<StreamRow>()
    private var wasRunning = false
    var hasPendingCompaction = false
        private set

    fun project(entries: List<Entry>, running: Boolean): List<StreamRow> {
        if (entries === previous && running == wasRunning) return rows
        val result = updateTail(entries, running) ?: run {
            val grouped = regroupTail(entries, running)
                ?: streamRows(entries, display, running, expandedTurns, hasOlder, unfoldedCallIds)
            hasPendingCompaction = grouped.any { it.pendingCompaction }
            grouped
        }
        previous = entries
        rows = result
        wasRunning = running
        return result
    }

    private fun regroupTail(entries: List<Entry>, running: Boolean): List<StreamRow>? {
        // The previous prompt always started a visual turn. Keeping that same boundary
        // preserves nextSeq on the preceding footer, even when steering within a turn.
        val start = previous.indexOfLast { it.type == "user_message" }
        if (start <= 0 || start >= entries.size || previous[start] !== entries[start]) return null
        val prompt = entries[start]
        var compaction: Entry? = null
        for (i in 0 until start) {
            val entry = entries[i]
            if (entry !== previous[i]) return null
            if (entry.type == "compaction") compaction = entry
        }
        // A same-turn prompt can leave a compaction open across this boundary. A new
        // async answer can also modify a question anywhere in the retained prefix.
        if (prompt.turn.isNotEmpty() && compaction?.turn == prompt.turn &&
            compaction.item.str("status") == "loading") return null
        for (i in start + 1 until entries.size) if (entries[i].isAsyncAnswer) return null

        val keep = rows.indexOfLast { it.entries.first() === prompt }
        if (keep <= 0) return null
        val tail = streamRows(entries.subList(start, entries.size), display, running, expandedTurns,
            hasOlder = false, unfoldedCallIds = unfoldedCallIds)
        return rows.subList(0, keep) + tail
    }

    private fun updateTail(entries: List<Entry>, running: Boolean): List<StreamRow>? {
        if (running != wasRunning || entries.isEmpty() || entries.size != previous.size) return null
        val next = entries.last()
        val old = previous.last()
        if (next.type != "assistant_message" && next.type != "reasoning") return null
        if (old.type != next.type || old.id != next.id || old.turn != next.turn || old.seq != next.seq) return null
        val row = rows.lastOrNull() ?: return null
        if (row.entries.singleOrNull() !== old) return null
        // A settled answer can change which rows are folded, even without a turn ID change.
        if (display == ChatDisplay.Turns && (!running || row.settledFooter(true) != null ||
            next.stamp?.str("status").orEmpty().isNotBlank())) return null
        if (entries !is TailSnapshot || !entries.sharesAllButLast(previous)) {
            // A provisional send can temporarily expose only a sublist of the timeline.
            for (index in 0 until entries.lastIndex) if (previous[index] !== entries[index]) return null
        }

        val footer = row.footer?.let {
            // A reasoning delta can extend a turn whose copy/fork anchor is an earlier row.
            if (it.entry !== old) it.copy(end = it.entry.footerEnd(next))
            else it.copy(
                entry = next,
                end = next.footerEnd(next),
                responses = TailSnapshot.replacingLast(it.responses, next.text),
            )
        }
        return TailSnapshot.replacingLast(rows, row.copy(entries = listOf(next), footer = footer))
    }
}

/**
 * Chronological input and output. Rows retain canonical IDs for restore, live updates and search.
 * Group only contiguous tools inside one visual turn. Keep assistant text and agent launches apart.
 */
internal fun streamRows(
    entries: List<Entry>,
    display: ChatDisplay = ChatDisplay.Grouped,
    running: Boolean = false,
    expandedTurns: Set<String> = emptySet(),
    hasOlder: Boolean = false,
    unfoldedCallIds: Set<String> = emptySet(),
): List<StreamRow> {
    val rows = timelineRows(entries, groupTools = display != ChatDisplay.Full)
    if (display != ChatDisplay.Turns) return rows
    return buildList {
        var start = 0
        while (start < rows.size) {
            var end = start + 1
            while (end < rows.size &&
                !beginsTurn(rows[end - 1].entries.last(), rows[end].entries.first())
            ) end++
            val turn = rows.subList(start, end)
            val footer = turn.last().settledFooter(running)
            if (footer == null || footer.hasRunning || footer.status == "turn_failed" ||
                footer.status == "turn_canceled" || footer.entry.type != "assistant_message" ||
                footer.entry.text.isBlank() || turn.any { it.pendingCompaction }
            ) {
                addAll(turn)
            } else {
                appendTurn(turn, footer, expandedTurns, start == 0 && hasOlder, unfoldedCallIds)
            }
            start = end
        }
    }
}

// Whitelist process rows. New event types, errors, provider changes, compacting markers,
// questions, launches and agent lifecycle events retain their own place in the transcript.
private val StreamRow.foldable: Boolean
    get() = when (type) {
        "assistant_message", "reasoning", "todo" -> true
        else -> entries.first().groupable
    }

private fun MutableList<StreamRow>.appendTurn(
    turn: List<StreamRow>,
    footer: StreamFooter,
    expandedTurns: Set<String>,
    hasOlder: Boolean,
    unfoldedCallIds: Set<String>,
) {
    // The last reply can span adjacent rows. Keep all of it, plus anything emitted after it.
    val last = turn.indexOfLast { it.id == footer.entry.id }
    val messageId = footer.entry.item.str("messageId")
    var reply = last
    while (reply > 0 && messageId.isNotBlank() && turn[reply - 1].type == "assistant_message" &&
        turn[reply - 1].entries.first().item.str("messageId") == messageId
    ) reply--
    if (reply <= 0) {
        addAll(turn)
        return
    }

    val before = turn.subList(0, reply)
    val hidden = before.flatMap { if (it.foldable) it.entries else emptyList() }
    val tools = hidden.filter { it.type == "tool_call" }
    // A final row ID survives prepends, unlike the first loaded row. It also distinguishes
    // multiple steered prompts that share a single runtime turn ID.
    val key = footer.entry.id
    val expanded = key in expandedTurns
    // Keep a live disclosure mounted on completion. Opening a nested tool in an already
    // expanded turn must not cause those individual calls to regroup.
    if ((tools.isEmpty() && hidden.none { it.type == "assistant_message" }) ||
        (!expanded && hidden.any { it.id in unfoldedCallIds })
    ) {
        addAll(turn)
        return
    }
    val partial = hasOlder && !turn.first().entries.first().trigger
    val summary = TurnSummary(key, expanded, tools, partial)
    var inserted = false
    var nestedIndex = 0
    for (row in before) {
        if (!row.foldable) {
            add(row)
            continue
        }
        if (!inserted) {
            add(StreamRow(hidden, turnSummary = summary))
            inserted = true
        }
        if (expanded) {
            for (entry in row.entries) add(StreamRow(listOf(entry), parentTurn = key, turnIndex = nestedIndex++))
        }
    }
    // The copy action follows the visible assistant text, without changing usage or fork anchors.
    for (i in reply..turn.lastIndex) {
        val row = turn[i]
        if (expanded || row.footer == null) add(row)
        else {
            val responses = footer.responses.takeLast(last - reply + 1)
            add(row.copy(footer = footer.copy(responses = responses)))
        }
    }
}

private fun timelineRows(entries: List<Entry>, groupTools: Boolean): List<StreamRow> = buildList {
    // Keep the raw events in history. A prepend or reconnect can supply either half later.
    // Codex async repeats the resolved detail verbatim in a steering message.
    // Only mark a pair as answered when the response follows the corresponding call.
    val asyncCalls = mutableMapOf<String, Int>()
    var pending = -1
    var start = 0
    while (start < entries.size) {
        var end = start + 1
        while (end < entries.size && !beginsTurn(entries[end - 1], entries[end])) end++
        val first = entries[start]
        var footerAt = -1
        var running = false
        val responses = mutableListOf<String>()
        for (i in start until end) {
            val row = entries[i]
            if (row.type == "assistant_message") responses.add(row.text)
            if (
                row.type == "assistant_message" ||
                    (row.type == "tool_call" &&
                        !row.trigger &&
                        (footerAt < 0 || entries[footerAt].type != "assistant_message"))
            )
                footerAt = i
            if (row.type == "tool_call" && row.toolStatus == "running" && !row.isLaunch)
                running = true
        }
        val footer =
            if (footerAt >= 0) {
                val source = entries[footerAt]
                StreamFooter(
                    source,
                    first.at.takeIf { first.trigger }.orEmpty(),
                    source.footerEnd(entries[end - 1]),
                    end == entries.size,
                    entries.getOrNull(end)?.seq,
                    running,
                    responses,
                )
            } else null
        var i = start
        while (i < end) {
            var limit = i + 1
            if (groupTools && entries[i].groupable)
                while (limit < end && entries[limit].groupable) limit++
            val group =
                if (limit == i + 1) listOf(entries[i]) else entries.subList(i, limit).toList()
            val row = StreamRow(group, footer.takeIf { limit == end })
            val entry = group.first()
            if (entry.type == "tool_call" && entry.item.str("name") == "request_user_input_async") {
                val body = entry.item.obj("detail").str("text")
                if (body.isNotBlank()) asyncCalls[body] = size
            } else if (asyncCalls.isNotEmpty() && entry.isAsyncAnswer) {
                asyncCalls.remove(entry.text.substringAfter("\n\n"))?.let { index ->
                    this[index] = this[index].copy(answeredAsync = true)
                }
            }
            val open = getOrNull(pending)
            if (open != null && entry.type == "user_message" &&
                (entry.turn.isEmpty() || entry.turn != open.entries.first().turn)
            ) pending = -1
            if (entry.type == "compaction") {
                val status = entry.item.str("status")
                val turn = open?.entries?.first()?.turn.orEmpty()
                if (status == "completed" && open != null &&
                    (turn.isEmpty() || entry.turn.isEmpty() || turn == entry.turn)
                ) {
                    // Both ids remain valid for search and reading-position restoration.
                    this[pending] = open.copy(entries = open.entries + entry)
                    if (row.footer != null) this[lastIndex] = last().copy(footer = row.footer)
                    pending = -1
                    i = limit
                    continue
                }
                pending = if (status == "loading") size else -1
            }
            add(row)
            i = limit
        }
        start = end
    }
    if (pending >= 0) {
        val row = this[pending]
        val turn = row.entries.first().turn
        val tail = entries.last().turn
        if (turn.isEmpty() || tail.isEmpty() || turn == tail)
            this[pending] = row.copy(pendingCompaction = true)
    }
}
