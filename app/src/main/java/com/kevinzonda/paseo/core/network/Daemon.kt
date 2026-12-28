package com.kevinzonda.paseo.core.network

import com.google.crypto.tink.subtle.Ed25519Sign
import com.kevinzonda.paseo.BuildConfig
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.chat.ArchiveEvents
import com.kevinzonda.paseo.feature.composer.CreationProgress
import com.kevinzonda.paseo.feature.composer.DictationEvents
import com.kevinzonda.paseo.feature.composer.RequestTimeout
import com.kevinzonda.paseo.feature.host.*
import com.kevinzonda.paseo.feature.media.BLOCK_CLIP_LIMIT
import com.kevinzonda.paseo.feature.media.RichTransfers
import com.kevinzonda.paseo.feature.provider.ProviderCatalog
import com.kevinzonda.paseo.feature.provider.ProviderUpdateEvents
import com.kevinzonda.paseo.feature.tools.PluginStreams
import com.kevinzonda.paseo.feature.tools.TunnelEvents
import com.kevinzonda.paseo.feature.tools.VoiceEvents
import com.kevinzonda.paseo.feature.tools.pluginInputFrame
import com.kevinzonda.paseo.feature.workspace.ProjectEvents
import com.kevinzonda.paseo.feature.workspace.canObserveSetup
import com.kevinzonda.paseo.feature.workspace.ensureProjectConfigResult
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString

class Refused(message: String) : IOException(message)

/** One socket generation. Never forward a pending command to a replacement connection. */
class Daemon(
    host: Host,
    private val event: (String, Json) -> Unit,
    private val terminal: (Int, ByteArray, Int) -> Unit = { _, _, _ -> },
) : WebSocketListener() {
    @Volatile var host = host
        private set

    // Socket metadata and local alias edits arrive on different threads. Only the
    // latest cached name may be inherited when a trial socket has no name of its own.
    private val hostLock = Any()
    private var hasServerName = false

    internal fun updateLabels(alias: String? = null, cachedHostname: String? = null): Host =
        synchronized(hostLock) {
            host = host.copy(
                alias = alias ?: host.alias,
                hostname = if (hasServerName) host.hostname else cachedHostname ?: host.hostname,
            )
            host
        }

    private fun acceptServerInfo(info: Json, initial: Boolean = false) = synchronized(hostLock) {
        if (initial) host = host.authenticated(info.str("serverId"), verifiedKey)
        host.reportedHostname(info)?.let { name ->
            hasServerName = true
            if (name != host.hostname) host = host.copy(hostname = name)
        }
    }

    internal val richTransfers = RichTransfers(::send)
    internal val projects = ProjectEvents()
    internal val archiveEvents = ArchiveEvents()
    internal val providerUpdates = ProviderUpdateEvents()
    internal val authEvents = McpEvents()
    internal val voice = VoiceEvents()
    internal val hostChannels = HostChannels(::send, ::binary)
    internal val providerCatalog = ProviderCatalog()
    internal val pluginStreams = PluginStreams(::send, ::release)
    internal val dictation = DictationEvents()
    internal val mcpEvents = McpEvents()
    internal val tunnelEvents = TunnelEvents()
    internal val tracks = AgentTracks()
    internal val timelineLock = kotlinx.coroutines.sync.Mutex()
    private val endpoint = host.endpoint
    private val connected = CompletableDeferred<Json>()
    val closed = CompletableDeferred<Throwable>()
    private val stopped = AtomicBoolean()
    @Volatile private var foregroundProbe: CompletableDeferred<Boolean>? = null
    internal val terminalDirectories = java.util.concurrent.CopyOnWriteArraySet<kotlinx.coroutines.channels.Channel<Json>>()
    internal val fileEvents = java.util.concurrent.CopyOnWriteArraySet<kotlinx.coroutines.channels.Channel<Json>>()
    internal val hostUsage = HostUsage()
    private val scopedUsage = ConcurrentHashMap<String, LinkedHashMap<String, Json>>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Json>>()
    private val updateProgress = ConcurrentHashMap<String, (String) -> Unit>()
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var relay: Relay? = null
    private val frames = FrameTransport()
    @Volatile private lateinit var socket: WebSocket
    private var challenged = false
    private var provedId = ""
    internal var verifiedKey = host.daemonKey
        private set

    suspend fun connect(): Json {
        try {
            relay = if (endpoint.relay) Relay(endpoint.key) else null
            socket = http.newWebSocket(Request.Builder().url(endpoint.url).build(), this)
            return withTimeout(18000) { connected.await() }
        } catch (e: Throwable) {
            close(e)
            throw e
        }
    }

    // Only expire a still-pending hello. A completed server_info or refusal wins
    // even when the main thread has not resumed the connection loop yet.
    internal fun expirePendingHandshake(): Boolean =
        ::socket.isInitialized && !stopped.get() &&
            connected.completeExceptionally(IOException(ui("连接超时")))

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
        worker.launch { guarded { frames.pump(::writeFrame) } }
        val secure = relay
        if (secure == null) guarded { greet() }
        else
            worker.launch {
                while (isActive && !connected.isCompleted) {
                    synchronized(this@Daemon) {
                        if (!secure.ready) webSocket.send(secure.hello)
                    }
                    delay(1000)
                }
            }
    }

    private fun greet() {
        val caps =
            json(
                "hello_rejection" to true,
                "evolvable_hello_rejection" to true,
                "device_auth" to true,
                "keeps_host_password" to host.keepsHostPassword(),
                "selective_agent_timeline" to true,
                "owned_subscriptions" to true,
                "explicit_event_subscriptions" to true,
                "agent_active_turn_behaviors" to true,
                "provider_subagents" to true,
                "provider_subagent_archive" to true,
                "projected_subagent_timeline" to true,
                "projectless_workspaces" to true,
                "workspace_archive_warnings" to true,
                "all_providers" to true,
                "background_agents" to true,
                "workspace_waiting_status" to true,
                "project_updates" to true,
                "workspace_setup_observation" to true,
                "workspace_setup_blocked" to true,
                "timeline_rewind_operations" to true,
                "binary_chunking_v1" to true,
                "frame_codecs" to org.json.JSONArray().put("deflate-raw"),
                "terminal_chunked_replay" to true,
                "terminal_reflowable_snapshot" to true,
                "compact_provider_snapshots" to true,
                "provider_snapshot_references" to true,
                "custom_mode_icons" to true,
                "plugin_timeline_items" to true,
                "plugin_binary_payloads" to true,
                "reasoning_merge_enum" to true,
                "timeline_notifications" to true,
                "timeline_provider_switches" to true,
                "timeline_replacement_invalidation" to true,
            )
        val auth =
            endpoint.password
                .takeIf { it.isNotEmpty() }
                ?.let { json("kind" to "password", "password" to it) }
        transmit(
            json(
                "type" to "hello",
                "protocolVersion" to 1,
                "clientType" to "mobile",
                "appVersion" to BuildConfig.VERSION_NAME,
                "clientId" to host.uid,
                "capabilities" to caps,
                "auth" to auth,
                "invite" to endpoint.invite.ifBlank { null },
                "device" to
                    json(
                        "alg" to "ed25519",
                        "publicKeyB64" to host.publicKey,
                        "label" to "Paseo Native · Android",
                    ),
            )
        )
    }

    // This subscription belongs to the socket. Reconnect recreates it once for all screens.
    suspend fun subscribeSession() {
        val info = connected.await()
        val access = TrackAccess(info)
        rpc(
            "session.events.set_subscription.request",
            json(
                "events" to
                    org.json.JSONArray(
                        listOfNotNull(
                            "agent.provider_subagents.update".takeIf { access.provider },
                            "agent.background_work.update".takeIf { access.background },
                            "project.update".takeIf { info.hostAllows("workspace.read") },
                            "workspace_setup_progress".takeIf {
                                !info.canObserveSetup() && info.hostAllows("workspace.read")
                            },
                            "providers_snapshot_update",
                            "agent_permission_request",
                            "agent_permission_resolved",
                        )
                    ),
                "notifications" to false,
            ),
        )
    }

    private var alerts: String? = null

    // Independent of the agent, provider and permission subscriptions. In particular, a
    // device with alerts disabled must not become the daemon's only notification recipient.
    internal suspend fun subscribeAttention(enabled: Boolean) {
        if (enabled == (alerts != null)) return
        if (enabled) {
            alerts = rpc("session.events.set_subscription.request", json(
                "events" to org.json.JSONArray(listOf(
                    "agent_attention_required", "terminal_attention_required"
                )),
                "notifications" to true,
            )).getString("subscriptionId")
        } else {
            rpc("subscription.release.request", json("subscriptionId" to alerts))
            alerts = null
        }
    }

    private fun verifyIdentity(id: String, key: String = verifiedKey) {
        if (
            id.isBlank() ||
                (endpoint.id.isNotEmpty() && id != endpoint.id) ||
                (provedId.isNotEmpty() && provedId != id) ||
                (host.daemonKey.isNotEmpty() && !sameDaemonKey(key, host.daemonKey)) ||
                (endpoint.relay && !sameDaemonKey(key, endpoint.key))
        )
            throw Refused(ui("主机身份不匹配，已取消连接"))
    }

    private fun prove(j: Json) {
        check(!challenged && !connected.isCompleted)
        val id = j.str("serverId", endpoint.id)
        val key = j.getString("daemonPublicKeyB64")
        verifyIdentity(id, key)
        verifiedKey = key
        challenged = true
        provedId = id
        val signature =
            Ed25519Sign(host.privateKey.bytes64())
                .sign(
                    listOf("paseo-device-auth/1", id, key, j.getString("nonce"))
                        .joinToString("\u0000")
                        .toByteArray()
                )
        transmit(
            json("type" to "hello.proof", "alg" to "ed25519", "signatureB64" to signature.b64())
        )
    }

    private fun transmit(j: Json) {
        check(!stopped.get()) { ui("连接已断开") }
        frames.enqueue(false, j.toString().toByteArray())
    }

    fun send(type: String, fields: Json) {
        transmit(json("type" to "session", "message" to fields.put("type", type)))
    }

    // The host loop owns one check per socket. A pong, any other session message or
    // even a download chunk proves the connection survived the background interval.
    internal suspend fun verifyForeground(windowMs: Long = 5_000L): Boolean {
        val activity = CompletableDeferred<Boolean>()
        foregroundProbe = activity
        try {
            // Match Paseo's two silence windows. A late first pong also counts in the second.
            repeat(2) {
                currentCoroutineContext().ensureActive()
                if (stopped.get()) return false
                send("ping", json("requestId" to "foreground-" + uuid(), "clientSentAt" to System.currentTimeMillis()))
                val alive = withTimeoutOrNull(windowMs) { activity.await() }
                if (alive != null) return alive && !stopped.get()
            }
            return activity.isCompleted && !stopped.get()
        } catch (e: IllegalStateException) {
            // A full local upload queue is not evidence that the peer has gone away.
            currentCoroutineContext().ensureActive()
            return !stopped.get()
        } finally {
            if (foregroundProbe === activity) foregroundProbe = null
        }
    }

    internal val creating = kotlinx.coroutines.flow.MutableStateFlow<CreationProgress?>(null)

    internal suspend fun createWithProgress(type: String, fields: Json, timeout: Long): Json {
        val kind = type.substringBefore('.')
        val info = connected.await()
        if (!info.obj("features").optBoolean("creationLifecycle"))
            return rpc(type, fields, timeout).getJSONObject(kind)
        val progress = CreationProgress(kind, fields.getString("idempotencyKey"))
        creating.value = progress
        try {
            val result = rpc(type, fields.put("subscribe", true), timeout).getJSONObject(kind)
            if (stopped.get()) throw IOException(ui("已断开"))
            return result
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            // A disconnect completes pending calls before closed is notified.
            if (!info.hostAllows("workspace.read") ||
                (!stopped.get() && failure !is RequestTimeout &&
                    progress.latest.value?.optBoolean("outcomeUnknown") != true)) throw failure
            if (failure is RequestTimeout && !stopped.get()) {
                val receipt = try {
                    rpc("creation.subscribe.request", progress.query(subscribe = false), 8000)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val completed = receipt?.optJSONObject("snapshot")?.let(progress::completed)
                if (completed != null && !stopped.get()) return completed
            }
            throw InterruptedCreation(progress, info.str("serverId"), fields.str("workspaceId"), failure)
        } finally {
            creating.compareAndSet(progress, null)
        }
    }

    suspend fun rpc(
        type: String,
        fields: Json = Json(),
        timeout: Long = 30000,
        collectUsage: Boolean = false,
        onUpdateProgress: ((String) -> Unit)? = null,
    ): Json =
        withContext(Dispatchers.IO) {
            val scoped = type == "usage.list_reports.request" &&
                (collectUsage || fields.str("agentId").isNotBlank())
            val id = when {
                scoped -> "agent-usage-" + uuid()
                type == "plugin.rpc.invoke.request" -> "plugin-rpc-" + uuid()
                else -> uuid()
            }
            val reply = CompletableDeferred<Json>()
            if (scoped) scopedUsage[id] = linkedMapOf()
            pending[id] = reply
            if (type == "daemon.update.request" && onUpdateProgress != null)
                updateProgress[id] = onUpdateProgress
            try {
                val catalog =
                    if (type == "get_providers_snapshot_request") providerCatalog.prepare(fields) else null
                if (type == "plugin.rpc.invoke.request" && fields.opt("input") is ByteArray)
                    binary(pluginInputFrame(id, fields))
                else send(type, fields.put("requestId", id))
                val p =
                    withTimeoutOrNull(timeout) { reply.await() }
                        ?: throw RequestTimeout(type)
                if (type == "read_project_config_request" || type == "write_project_config_request")
                    p.ensureProjectConfigResult()
                // Project removal returns a structured warning or a partial list of removals.
                // An undo from this or another device cancels the pending archive.
            val canceledArchive = type == "archive_workspace_request" && p.optBoolean("canceled")
            if (type != "project.remove.request" && !canceledArchive) p.problem()?.let { throw IOException(it) }
                if (type == "fs.file.write.request") {
                    val result = p.getJSONObject("result")
                    when (result.str("status")) {
                        "written" -> Unit
                        "conflict" -> throw IOException(
                            if (fields.optString("content").length > BLOCK_CLIP_LIMIT)
                                ui("主机文件已更改。请将本地修改另存为副本后重新打开文件。")
                            else ui("主机文件已更改。请复制本地修改后重新打开文件。")
                        )
                        else -> throw IOException(result.str("error", ui("写入未成功")))
                    }
                }
                catalog?.decode(p) ?: p
            } finally {
                if (scoped) scopedUsage.remove(id)
                if (onUpdateProgress != null) updateProgress.remove(id)
                pending.remove(id)
            }
        }

    private fun binary(data: ByteArray) {
        check(!stopped.get()) { ui("连接已断开") }
        frames.enqueue(true, data)
    }

    private suspend fun writeFrame(binary: Boolean, data: ByteArray) {
        while (socket.queueSize() > 2097152) delay(12)
        check(!stopped.get()) { ui("连接已断开") }
        val r = relay
        val payload = r?.seal(data, binary) ?: data
        check(
            if (r?.binary ?: binary) socket.send(payload.toByteString())
            else if (r == null) socket.send(data.decodeToString())
            else socket.send(payload.b64())
        ) {
            ui("消息未发送")
        }
    }

    suspend fun upload(name: String, mime: String, bytes: ByteArray): Json =
        withContext(Dispatchers.IO) {
            val id = uuid()
            val prefix = id.toByteArray()
            fun frame(op: Int, body: ByteArray = byteArrayOf()) =
                binary(byteArrayOf(op.toByte(), prefix.size.toByte()) + prefix + body)
            val modified = java.time.Instant.now().toString()
            val meta =
                json(
                        "fileName" to name,
                        "mime" to mime,
                        "encoding" to "binary",
                        "size" to bytes.size,
                        "modifiedAt" to modified,
                    )
                    .toString()
                    .toByteArray()
            require(meta.size < 65536)
            val reply = CompletableDeferred<Json>()
            pending[id] = reply
            try {
                send(
                    "file.upload.request",
                    json(
                        "requestId" to id,
                        "fileName" to name,
                        "mimeType" to mime,
                        "size" to bytes.size,
                        "modifiedAt" to modified,
                    ),
                )
                frame(16, byteArrayOf((meta.size shr 8).toByte(), meta.size.toByte()) + meta)
                withTimeout(120000) {
                    for (offset in bytes.indices step 131072) {
                        if (reply.isCompleted) break
                        while (socket.queueSize() + frames.queuedBytes > 2097152 && !closed.isCompleted) delay(12)
                        frame(17, bytes.copyOfRange(offset, minOf(bytes.size, offset + 131072)))
                    }
                    if (!reply.isCompleted) frame(18)
                    val result = reply.await()
                    result.problem()?.let { throw IOException(it) }
                    result.getJSONObject("file")
                }
            } finally {
                pending.remove(id)
            }
        }

    private inline fun guarded(block: () -> Unit) {
        if (!stopped.get())
            try {
                block()
            } catch (e: Exception) {
                close(e)
            }
    }

    override fun onMessage(webSocket: WebSocket, text: String) = guarded {
        val r = relay
        if (r == null) message(Json(frames.receiveText(text)))
        else if (!r.ready) {
            if (text.trimStart().startsWith("{"))
                synchronized(this) {
                    val envelope = Json(text)
                    if (envelope.str("type") == "e2ee_ready") {
                        r.finish(envelope)
                        greet()
                    }
                }
        } else if (!text.trimStart().startsWith("{")) receive(r.open(text.bytes64()))
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = guarded {
        receive(relay?.open(bytes.toByteArray()) ?: (true to bytes.toByteArray()))
    }

    private fun receive(frame: Pair<Boolean, ByteArray>) {
        foregroundProbe?.complete(true)
        val (binary, b) = frames.receive(frame) ?: return
        if (!binary) message(Json(b.decodeToString(throwOnInvalidSequence = true)))
        else if (connected.isCompleted && b.firstOrNull()?.toInt() == 0x30) hostChannels.binary(b)
        else if (connected.isCompleted && b.size >= 2 && b[0].toInt() in 0x10..0x12)
            richTransfers.frame(b)
        else if (connected.isCompleted && b.size >= 2 && b[0].toInt() in 0x20..0x21)
            pluginStreams.frame(b) { id, payload -> pending[id]?.complete(payload) }
        else if (connected.isCompleted && b.size >= 2 && (b[0].toInt() == 1 || b[0].toInt() in 4..8)) {
            terminal(b[1].toInt() and 255, b.copyOfRange(2, b.size), b[0].toInt())
        }
    }

    private fun message(j: Json) {
        when (j.str("type")) {
            "hello.challenge" -> prove(j)
            "hello.rejected" -> throw Refused(j.str("message", j.str("reason", ui("主机拒绝了连接"))))
            "session" -> {
                foregroundProbe?.complete(true)
                val m = j.obj("message")
                val p = m.obj("payload")
                val type = m.str("type")
                if (!connected.isCompleted) {
                    if (type == "status" && p.str("status") == "server_info") {
                        verifyIdentity(p.str("serverId"))
                        frames.negotiate(p.obj("features"))
                        acceptServerInfo(p, initial = true)
                        connected.complete(p)
                    }
                    return
                }
                // Keep agent-specific account data out of the global usage strip. Even
                // an update after cancellation must never escape to the shared listener.
                val requestId = p.str("requestId")
                if (type == "pong" && requestId.startsWith("foreground-")) return
                if (hostChannels.message(type, p) || pluginStreams.message(type, p)) return
                when (type) {
                    "agent.create.update", "workspace.create.update" -> {
                        creating.value?.update(p)
                        return
                    }
                    "terminals_changed" -> if (requestId.isBlank()) {
                        terminalDirectories.forEach { it.trySend(p) }
                        return
                    }
                    "workspace_setup_progress" -> return projects.progress(p)
                    "provider.installation.update.progress", "provider.installation.update.cleared" ->
                        return providerUpdates.emit(type, p)
                    "authentication.sources.update", "authentication.attempt.update" ->
                        return authEvents.emit(type, p)
                    "mcp_server.status.changed", "mcp_server.access.changed" -> return mcpEvents.emit(type, p)
                    "tunnel.exposure.changed" -> return tunnelEvents.accept(p)
                    "status" -> if (p.str("status") == "server_info") {
                        frames.negotiate(p.obj("features"))
                        acceptServerInfo(p)
                    }
                }
                voice.accept(type, p)
                if (type.startsWith("dictation_stream_")) {
                    dictation.accept(type, p)
                    return
                }
                if (type == "fs.file.update") {
                    fileEvents.forEach { it.trySend(p) }
                    return
                }
                if (type == "daemon.update.progress") {
                    updateProgress[requestId]?.invoke(p.str("phase"))
                    return
                }
                if (richTransfers.response(requestId, p)) return
                if (requestId.startsWith("agent-usage-")) {
                    val reports = scopedUsage[requestId] ?: return
                    if (type == "usage.list_reports.update") {
                        val report = p.obj("report")
                        if (report.id.isNotBlank()) reports[report.id] = report
                        return
                    }
                    if (type == "usage.list_reports.response") {
                        p.put("reports", org.json.JSONArray(reports.values.toList()))
                    }
                }
                val wait = pending[requestId]
                if (wait != null && !type.endsWith("_update") && !type.endsWith(".update"))
                    wait.complete(p)
                else event(type, p)
            }
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        close(IOException(ui("主机关闭了连接 ({0})", code)))
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = close(t)

    fun close(error: Throwable = IOException(ui("已断开"))) {
        if (!stopped.compareAndSet(false, true)) return
        foregroundProbe?.complete(false)
        hostChannels.close()
        frames.close()
        pluginStreams.close(error)
        richTransfers.close()
        worker.cancel()
        connected.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        if (::socket.isInitialized) socket.cancel()
        closed.complete(error)
    }

    private companion object {
        val http =
            OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).followRedirects(false).build()
    }
}

// Owned subscriptions must be retired on the socket which created them, even after a host switch.
internal fun Daemon.release(subscription: String?) {
    if (subscription.isNullOrBlank() || closed.isCompleted) return
    runCatching {
        send("subscription.release.request", json("subscriptionId" to subscription, "requestId" to uuid()))
    }
}
