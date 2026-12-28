package com.kevinzonda.paseo.core.network

import com.kevinzonda.paseo.core.protocol.canReadHostDirectory
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.feature.chat.Entry
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray

private const val MAX_ROUTE_ID = 256
private const val MAX_PAYLOAD = 100 * 1024 * 1024 - MAX_ROUTE_ID - 3
private const val CHANNEL_BYTES = (32 * 1024 * 1024 - MAX_ROUTE_ID - 3) / 6

internal fun hostRouteFrame(route: String, payload: ByteArray): ByteArray {
    val id = route.encodeToByteArray(throwOnInvalidSequence = true)
    require(id.size in 1..MAX_ROUTE_ID && payload.size <= MAX_PAYLOAD)
    val frame = ByteArray(3 + id.size + payload.size)
    frame[0] = 0x30
    frame[1] = (id.size shr 8).toByte()
    frame[2] = id.size.toByte()
    id.copyInto(frame, 3)
    payload.copyInto(frame, 3 + id.size)
    return frame
}

private fun routeOffset(frame: ByteArray): Int? {
    if (frame.size < 3 || frame[0].toInt() != 0x30) return null
    val length = ((frame[1].toInt() and 255) shl 8) or (frame[2].toInt() and 255)
    return (3 + length).takeIf { length in 1..MAX_ROUTE_ID && frame.size - it in 0..MAX_PAYLOAD }
}

// The outer transport need not compress bytes already encoded by a logical channel.
internal fun routedDeflate(frame: ByteArray): Boolean {
    val offset = routeOffset(frame) ?: return false
    return frame.size > offset + 4 && frame[offset].toInt() == 0x31 &&
        frame[offset + 1].toInt() == 1 && frame[offset + 3].toInt() and 4 != 0
}

internal fun Json.canBrowseRoute(target: Json?): Boolean {
    if (!canReadHostDirectory() || !workspaceAllows("workspace.read", hub = true) ||
        str("serverId").isBlank()) return false
    if (target == null) return obj("features").opt("hostMultiplexing") == true
    val id = target.str("serverId")
    return id.isNotBlank() && id != str("serverId") && target.opt("enabled") == true &&
        target.str("status") == "online" && target.workspaceAllows("workspace.read", hub = true)
}

/** Owned by a single physical daemon. An inner channel can never open a second hop. */
internal class HostChannels(
    private val send: (String, Json) -> Unit,
    private val write: (ByteArray) -> Unit,
) {
    private val active = ConcurrentHashMap<String, RoutedHostClient>()
    @Volatile private var stopped = false

    suspend fun <T> use(
        origin: Json,
        target: Json?,
        open: suspend (String, Json) -> Json,
        action: suspend (RoutedHostClient) -> T,
    ): T = withContext(Dispatchers.IO) {
        check(!stopped && origin.canBrowseRoute(target))
        val scope = uuid()
        val server = (target ?: origin).getString("serverId")
        var owned: RoutedHostClient? = null
        try {
            val response = if (target == null) {
                open("hosts.link.open.request", json("channelId" to scope, "flowControl" to true))
            } else {
                open("hosts.route.open.request", json("serverId" to server, "scopeId" to scope))
            }
            val route = response.getString("routeId")
            require(route.encodeToByteArray(throwOnInvalidSequence = true).size in 1..MAX_ROUTE_ID)
            val client = RoutedHostClient(
                server, route, target == null && response.opt("flowControl") == true, send, write,
            )
            check(active.putIfAbsent(route, client) == null)
            owned = client
            check(!stopped)
            client.handshake(scope)
            action(client)
        } finally {
            val client = owned
            if (client != null) {
                active.remove(client.route, client)
                client.finish()
            }
            // A cancelled open may have reached the server without returning a route ID.
            if (!stopped) runCatching {
                val fields = if (client != null) json("routeId" to client.route) else json("scopeId" to scope)
                send("hosts.route.close.request", fields)
            }
        }
    }

    fun message(type: String, payload: Json): Boolean {
        if (type != "hosts.route.frame" && type != "hosts.route.closed") return false
        val client = active[payload.str("subscriptionId")] ?: return true
        if (type == "hosts.route.closed" || payload.opt("binary") != false || payload.opt("data") !is String)
            client.finish()
        else client.receive(false, payload.getString("data").toByteArray())
        return true
    }

    fun binary(frame: ByteArray) {
        val offset = routeOffset(frame) ?: return
        val id = runCatching { frame.decodeToString(3, offset, throwOnInvalidSequence = true) }.getOrNull() ?: return
        active[id]?.receive(true, frame.copyOfRange(offset, frame.size))
    }

    fun close() {
        stopped = true
        active.values.forEach { it.finish() }
        active.clear()
    }
}

internal class RoutedHostClient(
    private val server: String,
    val route: String,
    private val flowControl: Boolean,
    private val send: (String, Json) -> Unit,
    private val write: (ByteArray) -> Unit,
) {
    private val frames = FrameTransport(frameBytes = CHANNEL_BYTES)
    private val greeting = CompletableDeferred<Unit>()
    @Volatile var canQueue = false
        private set
    private class Request(val expected: String, val reply: CompletableDeferred<Json> = CompletableDeferred())
    private val pending = ConcurrentHashMap<String, Request>()
    private var sequence = 0L
    @Volatile private var ended = false

    private suspend fun transmit(message: Json) {
        frames.send(false, message.toString().toByteArray()) { binary, data ->
            check(!ended && data.size <= CHANNEL_BYTES)
            if (binary) write(hostRouteFrame(route, data))
            else send("hosts.route.frame.request",
                json("routeId" to route, "binary" to false, "data" to data.decodeToString()))
        }
    }

    suspend fun handshake(scope: String) {
        // The authenticated physical link sets the permissions ceiling. Never copy device,
        // invitation, password, sessionPermissions, producer identity or proof from its hello.
        transmit(json(
            "type" to "hello", "protocolVersion" to 1, "clientType" to "mobile", "clientId" to scope,
            "capabilities" to json(
                "hello_rejection" to true, "evolvable_hello_rejection" to true,
                "owned_subscriptions" to true, "explicit_event_subscriptions" to true,
                "agent_active_turn_behaviors" to true,
                "selective_agent_timeline" to true, "projected_subagent_timeline" to true,
                "binary_chunking_v1" to true, "frame_codecs" to JSONArray().put("deflate-raw"),
            ),
        ))
        withTimeout(15000) { greeting.await() }
    }

    private suspend fun request(type: String, fields: Json): Json {
        val id = uuid()
        val request = Request(type.removeSuffix("_request") + "_response")
        pending[id] = request
        try {
            transmit(json("type" to "session", "message" to fields.put("type", type).put("requestId", id)))
            return withTimeout(30000) { request.reply.await() }
        } finally {
            pending.remove(id)
        }
    }

    suspend fun queueText(agent: Json, text: String, messageId: String): Boolean {
        require(canQueue && text.isNotBlank() && messageId.isNotBlank() && agent.id.isNotBlank())
        val latest = request("fetch_agent_request", json("agentId" to agent.id)).obj("agent")
        check(canQueue && latest.id == agent.id && latest.str("archivedAt").isBlank() &&
            latest.str("workspaceId") == agent.str("workspaceId") && latest.title == agent.title)
        val reply = request("send_agent_message_request", json(
            "agentId" to latest.id, "text" to text, "messageId" to messageId,
            "activeTurnBehavior" to "queue",
        ))
        check(reply.str("agentId") == latest.id && reply.optBoolean("accepted"))
        return reply.str("deliveryStatus") == "queued"
    }

    suspend fun agents(query: String): List<Json> {
        val page = request("fetch_agents_request", json(
            "filter" to json("query" to query.trim().ifEmpty { null }),
            "page" to json("limit" to 50),
        ))
        return page.rows("entries").map { it.obj("agent") }.filter { it.id.isNotBlank() }
    }

    suspend fun messages(agent: String): List<Entry> {
        val page = request("fetch_agent_timeline_request", json(
            "agentId" to agent, "direction" to "tail", "limit" to 80, "projection" to "projected",
        ))
        check(page.str("agentId") == agent)
        val timeline = Timeline()
        check(timeline.replace(page))
        return timeline.snapshot().filter {
            it.text.isNotBlank() && (it.type == "user_message" || it.type == "assistant_message")
        }
    }

    // Physical socket callbacks are ordered. Only a negotiated link acknowledges each delivered
    // physical frame, including incomplete chunks. A route's upstream link handles its own ACKs.
    fun receive(binary: Boolean, data: ByteArray) {
        if (ended) return
        try {
            val frame = frames.receive(binary to data)
            val envelope = frame?.let {
                check(!it.first)
                Json(it.second.decodeToString(throwOnInvalidSequence = true))
            }
            if (flowControl) send("hosts.link.ack.request", json("routeId" to route, "sequence" to ++sequence))
            if (envelope == null) return
            check(envelope.str("type") == "session")
            val message = envelope.obj("message")
            val type = message.str("type")
            val payload = message.obj("payload")
            if (type == "status" && payload.str("status") == "server_info") {
                check(payload.str("serverId") == server && payload.obj("features").opt("connectedHosts") == true)
                check(payload.workspaceAllows("workspace.read", hub = true))
                frames.negotiate(payload.obj("features"))
                canQueue = payload.workspaceAllows("workspace.write", hub = true) &&
                    payload.obj("features").optBoolean("agentActiveTurnBehaviors")
                greeting.complete(Unit)
                return
            }
            if (!greeting.isCompleted) return
            val request = pending[payload.str("requestId")] ?: return
            if (type == "rpc_error" || payload.problem() != null)
                request.reply.completeExceptionally(IOException())
            else if (type == request.expected) request.reply.complete(payload)
        } catch (_: Exception) {
            // A bad logical channel must not take down unrelated sessions or the parent socket.
            finish()
        }
    }

    fun finish() {
        ended = true
        frames.close()
        val failure = IOException(ui("主机通道已关闭"))
        greeting.completeExceptionally(failure)
        pending.values.forEach { it.reply.completeExceptionally(failure) }
    }
}
