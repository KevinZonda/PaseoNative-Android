package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.syncQueue
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

// Events arrive on the model's main dispatcher. A predictive transition may still own
// a second screen, and a daemon can reuse a subscription ID after reconnecting.
internal class LiveQueueEvents {
    private val active = mutableSetOf<LiveQueue>()

    fun accept(client: Daemon, payload: Json) {
        active.filter { it.client === client }.forEach { it.accept(payload) }
    }

    fun refresh(client: Daemon, id: String) {
        active.filter { it.client === client && it.id == id }.forEach { it.refresh() }
    }

    suspend fun watch(queue: LiveQueue, lifecycle: StateFlow<Lifecycle.State>? = null) {
        active.add(queue)
        try {
            queue.watch(lifecycle)
        } finally {
            active.remove(queue)
        }
    }
}

// Keep only the last acknowledged contents across transports. Subscription IDs,
// sequence numbers and pending mutations always belong to one socket.
internal class LiveQueue(val client: Daemon?, val id: String, previous: LiveQueue? = null) {
    var items: List<Json> by mutableStateOf(previous?.items.orEmpty())
        private set
    var held: Boolean by mutableStateOf(previous?.held ?: false)
        private set
    var loading by mutableStateOf(client != null)
        private set
    var error by mutableStateOf("")
        private set

    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private val early = mutableListOf<Json>()
    private var subscription = ""
    private var epoch = ""
    private var head = -1L

    fun refresh() {
        refreshes.trySend(Unit)
    }

    internal fun accept(payload: Json) {
        if (loading) {
            // The socket can deliver updates before the RPC coroutine gets back to Main.
            if (early.size < 64) early.add(payload) else refresh()
            return
        }
        if (subscription.isEmpty() || payload.str("subscriptionId") != subscription) return
        val seq = payload.optLong("seq", -1L)
        if (payload.str("epoch") != epoch || seq < 0 || payload.optLong("prevSeq", -1L) > head) {
            refresh()
            return
        }
        if (seq <= head) return
        val delta = payload.obj("event")
        if (!delta.has("upserts") || !delta.has("removals") || !payload.has("prevSeq")) {
            refresh()
            return
        }
        val next = items.associateByTo(linkedMapOf()) { it.id }
        for (change in delta.rows("upserts")) {
            val item = change.obj("value")
            if (item.id.isBlank()) return refresh()
            next[item.id] = item
        }
        for (change in delta.rows("removals")) next.remove(change.id)
        // The inner sequence orders messages. The outer one versions mutations to the collection.
        items = next.values.sortedBy { it.optLong("seq") }
        held = delta.obj("meta").optBoolean("held", held)
        head = seq
        Diagnostics.record(LogStep.Queue, count = items.size)
    }

    internal fun install(reply: Json) {
        val snapshot = reply.obj("snapshot")
        val messages = snapshot.rows("items").map { it.obj("value") }
        check(snapshot.optJSONArray("items") != null && messages.none { it.id.isBlank() }) {
            ui("队列响应不匹配")
        }
        epoch = reply.obj("sync").str("epoch")
        head = reply.obj("sync").optLong("headSeq", -1L)
        subscription = reply.str("subscriptionId")
        items = messages.sortedBy { it.optLong("seq") }
        held = snapshot.obj("meta").optBoolean("held")
        loading = false
        early.forEach(::accept)
        early.clear()
    }

    // A snapshot-only host has no push channel. Stop its timer while hidden and
    // poll immediately on return, even if the previous interval hadn't elapsed.
    // Explicit refreshes (e.g. after a send) and live subscriptions stay active.
    private suspend fun awaitSnapshotRefresh(lifecycle: StateFlow<Lifecycle.State>?) = coroutineScope {
        val timer = launch {
            if (lifecycle == null) delay(5_000)
            else {
                withTimeoutOrNull(5_000) { lifecycle.first { !it.isAtLeast(Lifecycle.State.STARTED) } }
                lifecycle.first { it.isAtLeast(Lifecycle.State.STARTED) }
            }
            refresh()
        }
        try {
            refreshes.receive()
        } finally {
            timer.cancel()
        }
    }

    internal suspend fun watch(lifecycle: StateFlow<Lifecycle.State>?) {
        val owner = client ?: return
        var subscribe = true
        try {
            while (currentCoroutineContext().isActive) {
                loading = true
                error = ""
                early.clear()
                owner.release(subscription)
                subscription = ""
                try {
                    // Capture and release a late subscription even when its chat has closed.
                    val reply = withContext(NonCancellable) {
                        owner.syncQueue(id, subscribe).also { subscription = it.str("subscriptionId") }
                    }
                    currentCoroutineContext().ensureActive()
                    install(reply)
                    Diagnostics.record(LogStep.QueueSync, count = items.size)
                    subscribe = subscription.isNotEmpty() && epoch.isNotEmpty() && head >= 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (subscribe && e is IOException && !owner.closed.isCompleted) {
                        // A snapshot-only daemon may reject subscribe rather than ignoring it.
                        subscribe = false
                        continue
                    }
                    if (owner.closed.isCompleted) return
                    Diagnostics.record(LogStep.QueueError, failure = e)
                    error = e.message ?: ui("队列操作失败")
                    loading = false
                }
                if (!subscribe && items.isNotEmpty() && error.isEmpty()) {
                    awaitSnapshotRefresh(lifecycle)
                } else refreshes.receive()
            }
        } finally {
            owner.release(subscription)
            early.clear()
        }
    }
}

@Composable
internal fun rememberLiveQueue(m: PaseoModel, id: String): LiveQueue {
    val info = m.info
    val supported = info.obj("features").optBoolean("agentMessageQueue") &&
        (!info.has("permissions") || "workspace.read" in info.values("permissions"))
    val client = m.daemon.takeIf { supported && id.isNotBlank() }
    val route = Conversation(m.active?.uid.orEmpty(), m.workspaceId, id)
    val previous = remember(route, supported, m.rich.refused) { object { var queue: LiveQueue? = null } }
    val queue = remember(client, previous) { LiveQueue(client, id, previous.queue) }
    SideEffect { previous.queue = queue }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(queue, lifecycle) {
        if (client != null) m.queueEvents.watch(queue, lifecycle.currentStateFlow)
    }
    return queue
}
