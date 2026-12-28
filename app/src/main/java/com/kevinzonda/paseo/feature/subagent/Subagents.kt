package com.kevinzonda.paseo.feature.subagent

import androidx.compose.runtime.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ChildOperation
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.providerSubagents
import com.kevinzonda.paseo.core.protocol.subagentTimeline
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/**
 * Provider-owned sessions have a separate descriptor stream and per-child projected timeline. This
 * controller only retains the currently selected parent's directory and the last transcript. Events
 * are delivered by the model's connection-owned session.events subscription.
 */
class Subagents {
    private var parent = ""
    private var host = ""
    internal var operation by mutableStateOf(ChildOperation())
        private set
    private var pausedAt by mutableStateOf<Long?>(null)
    private var directory by mutableStateOf(emptyMap<String, Json>())
    private var launchRows by mutableStateOf(emptyMap<String, Json>())
    private val recentAction = mutableStateMapOf<String, String>()
    private var changesDuringFetch: MutableMap<String, Json?>? = null
    private var timeline by mutableStateOf(SubagentLog())
    private var timelineId = ""
    private val requested = mutableSetOf<String>()
    private val removedIds = mutableSetOf<String>()
    private val removedCalls = mutableSetOf<String>()
    internal var revision by mutableIntStateOf(0)
        private set

    internal var detailRevision by mutableIntStateOf(0)
        private set

    internal var loading by mutableStateOf(false)
        private set

    internal var failure by mutableStateOf(false)
        private set

    internal var visible by mutableStateOf(false)
        private set

    internal var selected by mutableStateOf("")
        private set

    internal val history
        get() = timeline

    internal val all: List<Json> by derivedStateOf {
        (directory.values +
                launchRows.values.filterNot { launch ->
                    directory.containsKey(launch.id) || matchCall(launch.str("toolCallId")) != null
                })
            .sortedWith(
                compareByDescending<Json> { it.runningChild }
                    .thenByDescending { it.str("createdAt") }
                    .thenBy { it.id }
            )
    }

    internal fun find(id: String): Json? = directory[id] ?: launchRows[id]

    // Freeze once for the whole directory, including rows scrolled into view later.
    internal fun setOnline(online: Boolean, now: Long = System.currentTimeMillis()) {
        pausedAt = if (online) null else pausedAt ?: now
    }

    internal fun elapsed(child: Json, now: Long) = childElapsed(child, pausedAt ?: now)

    internal fun bind(hostId: String, parentId: String) {
        if (parent == parentId && host == hostId) return
        clear()
        parent = parentId
        host = hostId
    }

    fun clear() {
        operation = ChildOperation()
        pausedAt = null
        parent = ""
        host = ""
        directory = emptyMap()
        launchRows = emptyMap()
        recentAction.clear()
        requested.clear()
        removedIds.clear()
        removedCalls.clear()
        changesDuringFetch = null
        loading = false
        failure = false
        timelineId = ""
        timeline = SubagentLog()
        dismiss()
    }

    // A launch marker is useful on older hosts too, but "completed" only means the launcher
    // returned, not that the provider-owned child completed. Never invent a completion time.
    internal fun observeLaunches(entries: List<Entry>) {
        launchRows = entries.mapNotNull { launch(it) }.associateBy { it.id }
    }

    private fun launch(row: Entry): Json? {
        val detail = row.item.obj("detail")
        if (detail.str("type") != "sub_agent") return null
        val id = detail.str("childSessionId")
        if (id.isBlank() || id in removedIds || row.callId in removedCalls) return null
        return json(
            "id" to id,
            "parentAgentId" to parent,
            "title" to detail.str("subAgentType", id),
            "description" to detail.str("description"),
            "toolCallId" to row.callId,
            "status" to if (row.item.str("status") == "running") "running" else "unknown",
            "marker" to true,
        )
    }

    private fun matchCall(call: String) =
        if (call.isBlank()) null else directory.values.firstOrNull { it.str("toolCallId") == call }

    // Only the provider directory knows how the child is doing. Launch markers can outlive it.
    internal fun launchStatus(row: Entry): String? {
        val child = matchCall(row.callId) ?: directory[row.item.obj("detail").str("childSessionId")]
        return child?.str("status")
    }

    fun openLaunch(row: Entry) {
        val marker = launch(row)
        val id = matchCall(row.callId)?.id ?: marker?.id
        if (id.isNullOrBlank()) {
            showList()
            return
        }
        if (marker != null && id !in directory) launchRows = launchRows + (marker.id to marker)
        showChild(id)
    }

    fun showList() {
        selected = ""
        visible = true
        refresh()
    }

    fun showChild(id: String) {
        if (id.isBlank()) return
        if (id != timelineId) {
            timelineId = id
            timeline = SubagentLog()
        }
        selected = id
        visible = true
    }

    internal fun dismiss() {
        selected = ""
        visible = false
    }

    internal fun openParent() {
        val parentId = find(selected)?.str("parentSubagentId").orEmpty()
        if (parentId.isNotBlank() && find(parentId) != null && parentId != selected)
            showChild(parentId)
        else dismiss()
    }

    internal fun refresh() {
        revision++
    }

    internal fun refreshDetail() {
        detailRevision++
    }

    internal fun nowDoing(id: String) = recentAction[id].orEmpty()

    internal suspend fun loadList(client: Daemon, parentId: String) =
        loadList(parentId) { client.providerSubagents(parentId) }

    /**
     * Replay updates that overtook the list response. An old request must not write to a new host.
     */
    internal suspend fun loadList(parentId: String, fetch: suspend () -> Json) {
        if (parent != parentId) return
        val pending = mutableMapOf<String, Json?>()
        changesDuringFetch = pending
        loading = true
        failure = false
        try {
            val result = fetch()
            coroutineContext.ensureActive()
            if (changesDuringFetch !== pending || result.str("parentAgentId") != parentId) return
            val next =
                result
                    .rows("subagents")
                    .filter {
                        it.id.isNotBlank() &&
                            it.str("parentAgentId") == parent &&
                            it.str("archivedAt").isBlank()
                    }
                    .associateBy { it.id }
                    .toMutableMap()
            pending.forEach { (id, record) ->
                if (record == null) next.remove(id)
                else if (record.str("updatedAt") >= next[id]?.str("updatedAt").orEmpty())
                    next[id] = record
            }
            val matchingChild = launchRows[selected]?.str("toolCallId").orEmpty()
            for (value in next.values) {
                removedIds.remove(value.id)
                removedCalls.remove(value.str("toolCallId"))
            }
            directory = next
            matchCall(matchingChild)?.let { if (selected != it.id) showChild(it.id) }
            recentAction.keys
                .toList()
                .filter { next[it]?.runningChild != true }
                .forEach { recentAction.remove(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (changesDuringFetch === pending) failure = true
        } finally {
            if (changesDuringFetch === pending) {
                loading = false
                changesDuringFetch = null
            }
        }
    }

    private fun update(record: Json, fromSnapshot: Boolean = false) {
        val id = record.id
        if (id.isBlank() || record.str("parentAgentId") != parent) return
        val old = directory[id]
        if (old != null) {
            val order = record.str("updatedAt").compareTo(old.str("updatedAt"))
            if (order < 0 || (fromSnapshot && order == 0)) return
        }
        if (record.str("archivedAt").isNotBlank()) {
            remove(id)
            return
        }
        removedIds.remove(id)
        removedCalls.remove(record.str("toolCallId"))
        if (!record.runningChild) recentAction.remove(id)
        val previous = launchRows[selected]
        val replaceMarker =
            selected.isNotEmpty() &&
                selected !in directory &&
                previous != null &&
                record.str("toolCallId").isNotBlank() &&
                previous.str("toolCallId") == record.str("toolCallId") &&
                selected != id
        directory = directory + (id to record)
        changesDuringFetch?.set(id, record)
        if (replaceMarker) showChild(id)
    }

    private fun remove(id: String) {
        if (id.isBlank()) return
        val call = directory[id]?.str("toolCallId").orEmpty()
        removedIds.add(id)
        if (call.isNotBlank()) removedCalls.add(call)
        directory = directory - id
        changesDuringFetch?.set(id, null)
        launchRows = launchRows.filterValues {
            it.id != id && (call.isBlank() || call != it.str("toolCallId"))
        }
        recentAction.remove(id)
        if (timelineId == id) {
            timelineId = ""
            timeline = SubagentLog()
        }
        if (selected == id) showList()
    }

    fun accept(payload: Json) {
        if (parent.isBlank()) return
        if (payload.str("kind") == "upsert") {
            update(payload.obj("subagent"))
            return
        }
        if (payload.str("parentAgentId") != parent) return
        val id = payload.str("subagentId")
        if (id.isBlank()) return
        when (payload.str("kind")) {
            "remove" -> remove(id)
            "timeline" -> {
                if (id in removedIds) return
                if (id !in directory && requested.add(id)) refresh()
                val summary = childAction(payload.obj("item"))
                if (summary.isNotBlank()) recentAction[id] = summary else recentAction.remove(id)
                if (id == selected) timeline.live(payload)
            }
        }
    }

    internal suspend fun loadHistory(client: Daemon, older: Boolean = false) {
        val id = selected
        val target = timeline
        val root = parent
        if (id.isBlank() || root.isBlank() || target.loading) return
        val cursor = if (older) target.cursor ?: return else null
        target.begin(older)
        target.failure = false
        try {
            val response = client.subagentTimeline(root, id, cursor)
            coroutineContext.ensureActive()
            if (target !== timeline || selected != id) return
            require(response.str("subagentId") == id && response.str("parentAgentId") == root)
            response.optJSONObject("descriptor")?.let { update(it, true) }
            if (!target.install(response, older)) {
                if (older) refreshDetail() else target.failure = true
            }
            if (!older && find(id)?.runningChild == true) {
                target.rows.lastOrNull()?.let { recentAction[id] = childAction(it.item) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            target.failure = true
        } finally {
            target.finish()
        }
    }
}

internal val Json.runningChild
    get() = str("status") == "running"
internal val Json.childTitle
    get() = str("title", str("description", id))

internal fun childAction(item: Json): String {
    val detail = item.obj("detail")
    return when (item.str("type")) {
        "tool_call" ->
            if (item.str("status") != "running") ""
            else
                when (detail.str("type")) {
                    "read" ->
                        ui("读取 ") +
                            detail
                                .str("filePath", detail.str("path"))
                                .substringAfterLast('/')
                                .substringAfterLast('\\')
                    "edit",
                    "write" ->
                        ui("编辑 ") +
                            detail
                                .str("filePath", detail.str("path"))
                                .substringAfterLast('/')
                                .substringAfterLast('\\')
                    "shell" -> detail.str("command", ui("执行命令")).lineSequence().first().take(120)
                    "sub_agent" -> detail.str("description", ui("启动子代理"))
                    "search" -> ui("搜索 ") + detail.str("query")
                    else -> item.str("name", ui("调用工具"))
                }
        "reasoning" -> ui("正在思考")
        "assistant_message" -> ui("正在回复")
        else -> ""
    }
}

internal fun childElapsed(record: Json, now: Long): String {
    fun parse(key: String) = runCatching {
        Instant.parse(record.str(key)).toEpochMilli()
    }
        .getOrNull()
    val start = parse("createdAt") ?: return ""
    val end = if (record.runningChild) now else parse("updatedAt") ?: return ""
    val seconds = ((end - start) / 1000).coerceAtLeast(0L)
    return when {
        seconds >= 3600 -> ui("{0} 时 {1} 分", seconds/3600, seconds%3600/60)
        seconds >= 60 -> ui("{0} 分 {1} 秒", seconds/60, seconds%60)
        else -> ui("{0} 秒", seconds)
    }
}
