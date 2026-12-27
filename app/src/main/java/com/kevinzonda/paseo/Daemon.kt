package com.kevinzonda.paseo

import com.google.crypto.tink.subtle.Ed25519Sign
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
    val host: Host,
    private val event: (String, Json) -> Unit,
    private val terminal: (Int, ByteArray, Boolean) -> Unit = { _, _, _ -> },
) : WebSocketListener() {
    internal val richTransfers = RichTransfers(::send)
    internal val tracks = AgentTracks()
    internal val timelineLock = kotlinx.coroutines.sync.Mutex()
    private val endpoint = host.endpoint
    private val connected = CompletableDeferred<Json>()
    val closed = CompletableDeferred<Throwable>()
    private val stopped = AtomicBoolean()
    internal val fileEvents = java.util.concurrent.CopyOnWriteArraySet<kotlinx.coroutines.channels.Channel<Json>>()
    private val scopedUsage = ConcurrentHashMap<String, LinkedHashMap<String, Json>>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Json>>()
    private val updateProgress = ConcurrentHashMap<String, (String) -> Unit>()
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var relay: Relay? = null
    private lateinit var socket: WebSocket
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

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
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
        val access = TrackAccess(connected.await())
        rpc(
            "session.events.set_subscription.request",
            json(
                "events" to
                    org.json.JSONArray(
                        listOfNotNull(
                            "agent.provider_subagents.update".takeIf { access.provider },
                            "agent.background_work.update".takeIf { access.background },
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

    @Synchronized
    private fun transmit(j: Json) {
        check(!stopped.get()) { ui("连接已断开") }
        val text = j.toString()
        check(socket.send(relay?.seal(text.toByteArray(), false)?.b64() ?: text)) { ui("消息未发送") }
    }

    fun send(type: String, fields: Json) {
        transmit(json("type" to "session", "message" to fields.put("type", type)))
    }

    suspend fun rpc(
        type: String,
        fields: Json = Json(),
        timeout: Long = 30000,
        onUpdateProgress: ((String) -> Unit)? = null,
    ): Json =
        withContext(Dispatchers.IO) {
            val scoped = type == "usage.list_reports.request" && fields.str("agentId").isNotBlank()
            val id = if (scoped) "agent-usage-" + uuid() else uuid()
            val reply = CompletableDeferred<Json>()
            if (scoped) scopedUsage[id] = linkedMapOf()
            pending[id] = reply
            if (type == "daemon.update.request" && onUpdateProgress != null)
                updateProgress[id] = onUpdateProgress
            try {
                send(type, fields.put("requestId", id))
                val p =
                    withTimeoutOrNull(timeout) { reply.await() }
                        ?: throw IOException(ui("请求超时 · {0}", type))
                if (type == "read_project_config_request" || type == "write_project_config_request")
                    p.ensureProjectConfigResult()
                p.problem()?.let { throw IOException(it) }
                if (type == "fs.file.write.request") {
                    val result = p.getJSONObject("result")
                    when (result.str("status")) {
                        "written" -> Unit
                        "conflict" -> throw IOException(ui("主机文件已更改。请复制本地修改后重新打开文件。"))
                        else -> throw IOException(result.str("error", ui("写入未成功")))
                    }
                }
                p
            } finally {
                if (scoped) scopedUsage.remove(id)
                if (onUpdateProgress != null) updateProgress.remove(id)
                pending.remove(id)
            }
        }

    @Synchronized
    private fun binary(data: ByteArray) {
        val r = relay
        val payload = r?.seal(data, true) ?: data
        check(
            if (r == null || r.binary) socket.send(payload.toByteString())
            else socket.send(payload.b64())
        ) {
            ui("上传队列已满")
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
                        while (socket.queueSize() > 2097152 && !closed.isCompleted) delay(12)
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
        if (r == null) message(Json(text))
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
        val b = frame.second
        if (!frame.first) message(Json(b.decodeToString()))
        else if (connected.isCompleted && b.size >= 2 && b[0].toInt() in 0x10..0x12)
            richTransfers.frame(b)
        else if (connected.isCompleted && b.size >= 2 && b[0].toInt() in listOf(1, 5)) {
            terminal(b[1].toInt() and 255, b.copyOfRange(2, b.size), b[0].toInt() == 5)
        }
    }

    private fun message(j: Json) {
        when (j.str("type")) {
            "hello.challenge" -> prove(j)
            "hello.rejected" -> throw Refused(j.str("message", j.str("reason", ui("主机拒绝了连接"))))
            "session" -> {
                val m = j.obj("message")
                val p = m.obj("payload")
                val type = m.str("type")
                if (!connected.isCompleted) {
                    if (type == "status" && p.str("status") == "server_info") {
                        verifyIdentity(p.str("serverId"))
                        connected.complete(p)
                    }
                    return
                }
                // Keep agent-specific account data out of the global usage strip. Even
                // an update after cancellation must never escape to the shared listener.
                val requestId = p.str("requestId")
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
