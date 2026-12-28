package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import java.time.Instant

internal enum class McpSnapshot(val request: String, val event: String) {
    Status("mcp_server.get_status.request", "mcp_server.status.changed"),
    Access("mcp_server.access.list.request", "mcp_server.access.changed");

    fun decode(payload: Json): Json = when (this) {
        Status -> payload.getJSONObject("status").also { it.mcpConfig() }
        Access -> payload.also { it.getJSONArray("credentials") }
    }
}

internal suspend fun Daemon.observeMcp(
    snapshot: McpSnapshot,
    connected: () -> Boolean,
    update: (Json) -> Unit,
) = mcpEvents.observe(snapshot.event, {
    check(connected())
    rpc(snapshot.request, json("observe" to true), timeout = 8000)
}, this::release) { payload ->
    if (connected()) update(snapshot.decode(payload))
}

internal enum class McpOperation(val request: String) {
    Token("mcp_server.tokens.create.request"),
    Code("mcp_server.approval_codes.create.request"),
    Revoke("mcp_server.credentials.revoke.request"),
    Decide("mcp_server.approvals.decide.request"),
    Configure("mcp_server.configure.request")
}

internal sealed interface McpResult {
    class Conflict(val current: McpConfig) : McpResult
    object Expired : McpResult
    object AlreadyRevoked : McpResult
    object Applied : McpResult
}

// Never retain the issuing reply in a model, saved state or the access listing.
internal class McpSecret(val title: String, val value: String, val expires: Instant?) : McpResult

internal class McpAction(
    val title: String,
    val detail: String,
    val operation: McpOperation,
    val fields: Json,
    val before: McpConfig? = null,
    val approval: Json? = null,
) {
    // Only submit against the settings or the browser request shown during confirmation.
    suspend fun submit(
        connected: () -> Boolean,
        rpc: suspend (String, Json) -> Json,
    ): McpResult? {
        if (!connected()) return null
        before?.let {
            val latest = rpc(McpSnapshot.Status.request, Json()).getJSONObject("status").mcpConfig()
            if (latest != it) return McpResult.Conflict(latest)
        }
        approval?.let { previous ->
            val current = rpc(McpSnapshot.Access.request, Json()).rows("approvals").find { it.id == previous.id }
            if (!sameHostValue(previous, current) || Instant.parse(previous.str("expiresAt")) <= Instant.now())
                return McpResult.Expired
        }
        if (!connected()) return null
        val reply = rpc(operation.request, fields)
        if (!connected()) return null
        return when (operation) {
            McpOperation.Token -> McpSecret(title, reply.getString("token"),
                reply.obj("credential").str("expiresAt").takeIf { it.isNotEmpty() }?.let(Instant::parse))
            McpOperation.Code -> McpSecret(title, reply.getString("code"), Instant.parse(reply.getString("expiresAt")))
            McpOperation.Revoke -> if (reply.getBoolean("revoked")) McpResult.Applied else McpResult.AlreadyRevoked
            McpOperation.Configure, McpOperation.Decide -> McpResult.Applied
        }
    }
}

internal suspend fun Daemon.submitMcp(action: McpAction, connected: () -> Boolean) =
    action.submit(connected) { type, fields -> rpc(type, fields) }
