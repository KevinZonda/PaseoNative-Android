package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.CacheCoordinator
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.TimelinePage
import com.kevinzonda.paseo.core.protocol.subscribeTimeline
import com.kevinzonda.paseo.core.protocol.timelinePage
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.core.storage.ReadingSpot
import com.kevinzonda.paseo.id
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

internal class TimelineController(private val model: PaseoModel, private val cache: CacheCoordinator) {
    var entries by mutableStateOf(listOf<Entry>())
    var older by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var paging by mutableStateOf(false)
    var pagingFailed by mutableStateOf(false)
        private set
    private var selection: Job? = null
    private var foregroundSync: Job? = null
    private var timeline = Timeline()
    internal var timelineEpoch by mutableStateOf("")
    internal var timelineRevision by mutableIntStateOf(0)
    internal val timelineBefore get() = timeline.cursor?.optLong("seq")
    private var subscription: String? = null
    private val writes = HistorySaveBatch({ model.scope }, ::saveHistory)
    private val updates = TimelinePublishBatch(model::act, ::render, writes)
    var openedKey: Conversation? = null
        private set
    var messageTime by mutableLongStateOf(0L)
        private set
    internal var restoreSpot by mutableStateOf<ReadingSpot?>(null)
    private var lastSpot: ReadingSpot? = null

    fun flush() = writes.flush()

    fun resetCache() {
        writes.cancel()
        messageTime = 0
    }

    fun clear() {
        flush()
        openedKey = null
        messageTime = 0
        lastSpot = null
        restoreSpot = null
        selection?.cancel()
        foregroundSync?.cancel()
        updates.cancel()
        entries = emptyList()
        older = false
        loading = false
        paging = false
        pagingFailed = false
        timeline = Timeline()
        timelineEpoch = ""
    }

    fun disconnected() {
        foregroundSync?.cancel()
        updates.flush()
        flush()
        subscription = null
    }

    fun detach() {
        foregroundSync?.cancel()
        model.daemon?.release(subscription)
        subscription = null
    }

    fun release() { model.act { subscribe("") } }

    private fun saveHistory() {
        val key = openedKey ?: return
        if (model.active?.uid != key.host || model.agent?.id != key.agent || model.workspaceId != key.workspace) return
        val history = model.sentDocuments.cached(timeline.history() ?: return)
        messageTime = history.savedAt
        cache.storeHistory(key, history, lastSpot)
    }

    fun scheduleSave() = writes.request(updates.background)

    internal fun readingSpot(id: String) = lastSpot.takeIf { openedKey?.agent == id }

    internal fun savePosition(id: String, spot: ReadingSpot?) {
        val key = openedKey ?: return
        if (key.agent != id || entries.isEmpty() || spot == lastSpot) return
        lastSpot = spot
        cache.storeSpot(key, spot)
    }

    fun onEvent(type: String, p: Json, id: String) {
        when (type) {
            "agent.timeline.replacement" -> if (id == model.agentId && model.daemon != null) watch(id, true)
            "agent.timeline.rewind" -> if (id == model.agentId && model.daemon != null) {
                if (!timeline.rewind(p)) watch(id, true)
                else {
                    timelineRevision++
                    if (!loading) publish(true)
                }
            }
            "agent_stream" -> {
                if (model.daemon == null) return
                val event = p.obj("event")
                val finished = when (event.str("type")) {
                    "turn_completed", "turn_failed", "turn_canceled" -> true
                    else -> false
                }
                // A final event from the previous subscription can arrive after a tab switch.
                if (finished) model.pendingTurns.keys.firstOrNull { it.agent == id }?.let {
                    model.pendingTurns.remove(it)
                }
                if (id != model.agentId) return
                if (!timeline.delta(p)) {
                    watch(id)
                    return
                }
                if (!loading) {
                    if (finished) publish(true)
                    else if (updates.background) {
                        updates.request(event.optJSONObject("item")?.str("type"), model.notices.tracking)
                    } else updates.request()
                }
                if (finished) model.reloadAgent(id)
            }
        }
    }

    private fun render() {
        timelineEpoch = timeline.currentEpoch
        entries = timeline.snapshot()
        older = timeline.cursor != null
    }

    private fun publish(immediate: Boolean = false) {
        updates.cancel()
        render()
        if (immediate) writes.saveNow() else scheduleSave()
    }

    private suspend fun subscribe(id: String) {
        val c = model.daemon ?: return
        c.timelineLock.withLock {
            if (model.daemon !== c || model.agentId != id) return@withLock
            val old = subscription
            val created = withContext(NonCancellable) { c.subscribeTimeline(id) }
            if (c !== model.daemon || !currentCoroutineContext().isActive) {
                c.release(created)
                return@withLock
            }
            subscription = created
            if (old != created) c.release(old)
        }
    }

    private suspend fun fetchAfter(
        c: Daemon,
        id: String,
        epoch: String,
        since: Long,
    ): List<Json>? {
        var current = since
        val pages = mutableListOf<Json>()
        do {
            val cursor = json("epoch" to epoch, "seq" to current)
            val page = c.timelinePage(id, TimelinePage.After, cursor)
            if (
                page.optBoolean("reset") ||
                    page.optBoolean("gap") ||
                    page.optBoolean("staleCursor") ||
                    page.str("epoch") != epoch
            )
                return null
            pages.add(page)
            if (!page.optBoolean("hasNewer")) break
            val next = page.obj("endCursor").optLong("seq")
            if (next <= current || pages.size >= 20) return null
            current = next
        } while (true)
        return pages
    }

    internal fun onBackground() {
        updates.backgroundChanged(true)
        // The next resume needs its own check even if this request is still in flight.
        foregroundSync?.cancel()
    }

    internal fun onForeground() {
        // A stopped activity may have received text even if the socket is now gone.
        updates.backgroundChanged(false)
        if (model.page != Page.Chat) return
        val c = model.daemon ?: return
        val key = openedKey ?: return
        val target = timeline
        val since = target.currentHead
        if (loading || target.currentEpoch.isEmpty() || foregroundSync?.isActive == true) return
        fun current() = model.daemon === c && target === timeline && key.agent == model.agentId &&
            key.host == model.active?.uid && key.workspace == model.workspaceId
        if (!current()) return
        foregroundSync = model.scope.launch {
            try {
                val pages = fetchAfter(c, key.agent, target.currentEpoch, since)
                if (!current()) return@launch
                if (pages == null) {
                    // Only a reset, gap or unbounded catch-up needs the normal tail recovery.
                    if (target.currentHead == since) watch(key.agent, true)
                } else if (target.resumeAfter(since, pages)) {
                    if (pages.any { it.rows("retirements").isNotEmpty() }) timelineRevision++
                    publish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best effort. The existing subscription and connection monitor own recovery.
            }
        }
    }

    fun watch(id: String, fresh: Boolean = false) {
        val uid = model.active?.uid ?: return
        if (id.isBlank() || id != model.agentId) return
        val key = Conversation(uid, model.workspaceId, id)
        flush()
        val first = openedKey != key
        // Preserve the latest local rows if refreshing the same chat fails mid-request.
        if (first) updates.cancel() else updates.flush()
        if (first && openedKey != null) {
            restoreSpot = null
            lastSpot = null
            timelineEpoch = ""
            entries = emptyList()
            messageTime = 0
            older = false
        }
        val prior = if (first) null else timeline.history()
        val warm = if (prior == null) cache.recentChats[key] else null
        openedKey = key
        selection?.cancel()
        foregroundSync?.cancel()
        val target = Timeline()
        timeline = target
        loading = true
        paging = false
        pagingFailed = false
        val token = model.selected?.cacheGeneration
        val c = model.daemon
        // Paint the correct conversation before queuing any disk or network work. Keep
        // the live Timeline empty until catch-up has merged events racing the subscription.
        fun show(history: History, spot: ReadingSpot?) {
            model.sentDocuments.restore(history)
            timelineEpoch = history.epoch
            entries = history.entries
            messageTime = history.savedAt
            older = history.older != null
            if (first) {
                restoreSpot = spot
                lastSpot = spot
            }
        }
        if (warm != null) show(warm.history, warm.spot)
        selection = model.act {
            var saved = prior ?: warm?.history
            var committed = false
            try {
                if (saved == null) {
                    val read = runCatching {
                        cache.readHistory(key, first)
                    }
                    currentCoroutineContext().ensureActive()
                    if (target !== timeline) return@act
                    if (token == model.selected?.cacheGeneration) {
                        val pair = read.onFailure { model.selected?.cacheError = true }.getOrNull()
                        saved = pair?.first
                        if (saved != null) {
                            show(saved, pair?.second)
                            cache.recentChats.save(key, saved, lastSpot)
                        }
                    }
                }
                if (c == null || model.daemon !== c || target !== timeline) return@act
                subscribe(id)
                if (model.daemon !== c || target !== timeline) return@act
                // Keep stale rows rendered until the complete response and racing deltas agree.
                val caught =
                    !fresh &&
                        saved != null &&
                        saved.epoch.isNotEmpty() &&
                        fetchAfter(c, id, saved.epoch, saved.checkpoint)?.let { target.catchUp(saved, it) } == true
                if (!caught) {
                    val result = c.timelinePage(id, TimelinePage.Tail)
                    if (target !== timeline || model.daemon !== c) return@act
                    if (!target.replace(result)) {
                        watch(id, true)
                        return@act
                    }
                }
                if (model.daemon === c && target === timeline) {
                    committed = true
                    publish(true)
                }
            } finally {
                if (target === timeline) {
                    if (!committed) {
                        val known = saved
                        if (known != null) target.restore(known) else timeline = Timeline()
                    }
                    loading = false
                }
            }
        }
    }

    fun more(inlineErrors: Boolean = false) {
        val cursor = timeline.cursor ?: return
        val client = model.daemon ?: return
        if (paging || loading) return
        val agent = model.agentId
        pagingFailed = false
        paging = true
        val target = timeline
        model.act {
            try {
                val result = client.timelinePage(agent, TimelinePage.Before, cursor)
                if (target !== timeline || model.daemon !== client || model.agentId != agent) return@act
                if (target.prepend(result)) {
                    publish(true)
                } else {
                    // Refresh an invalid cursor once, but never loop on a stale host response.
                    watch(agent, true)
                    pagingFailed = true
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (target !== timeline || model.daemon !== client || model.agentId != agent) return@act
                pagingFailed = true
                if (!inlineErrors) throw e
            } finally {
                if (target === timeline) paging = false
            }
        }
    }
}

/** Consume all deltas in wire order, but publish a snapshot only when a reader needs it. */
internal class TimelinePublishBatch(
    private val launch: (suspend () -> Unit) -> Job,
    private val render: () -> Unit,
    private val writes: HistorySaveBatch,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    var background = false
        private set
    private var pending = false
    private var job: Job? = null

    fun backgroundChanged(stopped: Boolean) {
        if (background == stopped) return
        background = stopped
        flush()
        writes.flush()
    }

    fun request(itemType: String? = null, tracking: Boolean = false) {
        pending = true
        if (background && itemType == "user_message") {
            // In-flight send and stop handlers look for the echoed message ID.
            flush()
            writes.saveNow()
            return
        }
        // Make every delta flushable even within the frame or while rendering is suspended.
        writes.request(background)
        if (background && (!tracking || itemType != "tool_call")) return
        if (job?.isActive == true) return
        job = launch {
            // A tracking notification reads the running tool from the latest entries.
            wait(if (background) 1_000L else 40L)
            pending = false
            render()
        }
    }

    fun flush() {
        if (!pending) return
        cancel()
        render()
    }

    fun cancel() {
        job?.cancel()
        job = null
        pending = false
    }
}

/**
 * Main-thread debounce with a bounded delay for uninterrupted streams. Keep a single
 * timer and read the latest snapshot only when due. Switching sessions can cancel
 * the timer's scope before clear() flushes the outgoing chat.
 */
internal class HistorySaveBatch(
    private val scope: () -> CoroutineScope,
    private val save: () -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private var timer: Job? = null
    private var quietAt = 0L

    fun request(background: Boolean = false) {
        val start = now()
        // A hidden stream can batch more of the compressed, encrypted history.
        // Turn completion, disconnection and visibility changes still flush immediately.
        quietAt = start + if (background) 3_000 else 700
        if (timer != null) return
        timer = scope().launch(start = CoroutineStart.LAZY) {
            val deadline = start + if (background) 15_000 else 5_000
            while (true) {
                val remaining = minOf(quietAt, deadline) - now()
                if (remaining <= 0) break
                wait(remaining)
            }
            timer = null
            save()
        }
        timer?.start()
    }

    fun flush() {
        if (timer != null) saveNow()
    }

    fun saveNow() {
        cancel()
        save()
    }

    fun cancel() {
        timer?.cancel()
        timer = null
    }
}
