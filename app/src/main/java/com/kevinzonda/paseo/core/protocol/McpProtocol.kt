package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import java.net.URI
import java.time.Instant
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Both MCP streams send complete snapshots. Register before requesting to cover immediate pushes. */
internal class McpEvents {
    private val listeners = CopyOnWriteArraySet<(String, Json) -> Unit>()

    fun emit(type: String, payload: Json) = listeners.forEach { it(type, payload) }

    suspend fun observe(
        event: String,
        subscribe: suspend () -> Json,
        release: (String) -> Unit,
        update: (Json) -> Unit,
    ) {
        val inbox = Channel<Json>(Channel.UNLIMITED)
        val listener: (String, Json) -> Unit = { type, payload ->
            if (type == event) inbox.trySend(payload)
        }
        listeners.add(listener)
        var id = ""
        try {
            val initial = withContext(NonCancellable) {
                subscribe().also { id = it.str("subscriptionId") }
            }
            currentCoroutineContext().ensureActive()
            update(initial)
            if (id.isEmpty()) return
            for (payload in inbox) {
                if (payload.str("subscriptionId") == id) update(payload)
            }
        } finally {
            listeners.remove(listener)
            inbox.cancel()
            if (id.isNotEmpty()) release(id)
        }
    }
}

internal enum class McpGrant(vararg val permissions: String) {
    Read("daemon.read", "workspace.read"),
    Orchestrate("daemon.read", "workspace.read", "workspace.write"),
    Full("daemon.read", "workspace.read", "workspace.write", "workspace.manage", "automation.manage");

    fun fields() = json("permissions" to JSONArray(permissions.toList()))
}

internal class McpAccess(info: Json) {
    private val features = info.obj("features")
    val supported = features.optBoolean("mcpServer")
    val oauth = supported && features.optBoolean("mcpServerOAuth")
    val network = supported && info.hostAllows("tunnel.manage")
    val status = network || (supported && info.hostAllows("daemon.read"))
    val manage = supported && info.hostAllows("access.manage")
    val grants = McpGrant.entries.filter { manage && it.permissions.all(info::hostAllows) }
}

internal data class McpConfig(
    val enabled: Boolean,
    val publicUrl: String,
    val provider: String,
    val bearer: Boolean,
    val oauth: Boolean,
    val defaults: List<String>,
) {
    val open get() = !bearer && !oauth

    // Carry only deliberate edits onto a reviewed host snapshot. The next save still rechecks it.
    fun rebase(before: McpConfig, latest: McpConfig) = McpConfig(
        enabled = if (enabled != before.enabled) enabled else latest.enabled,
        publicUrl = if (publicUrl.trim() != before.publicUrl) publicUrl else latest.publicUrl,
        provider = if (provider != before.provider) provider else latest.provider,
        bearer = if (bearer != before.bearer) bearer else latest.bearer,
        oauth = if (oauth != before.oauth) oauth else latest.oauth,
        defaults = if (defaults != before.defaults) defaults else latest.defaults,
    )

    // Missing keys preserve the host value. Only an explicit null removes a URL or tunnel.
    fun patch(before: McpConfig, access: McpAccess): Json {
        val patch = Json()
        if (access.network) {
            if (enabled != before.enabled) patch.put("enabled", enabled)
            if (publicUrl.trim() != before.publicUrl) patch.put("publicUrl", publicUrl.trim().ifEmpty { Json.NULL })
            if (provider != before.provider) patch.put("tunnelProviderId", provider.ifEmpty { Json.NULL })
        }
        if (access.manage) {
            val auth = Json()
            if (bearer != before.bearer) auth.put("bearerTokens", bearer)
            if (access.oauth && oauth != before.oauth) auth.put("oauth", oauth)
            if (defaults != before.defaults) auth.put("defaultPermissions", JSONArray(defaults))
            if (auth.length() > 0) patch.put("auth", auth)
        }
        return patch
    }
}

internal fun Json.mcpConfig(): McpConfig {
    val auth = getJSONObject("auth")
    return McpConfig(
        getBoolean("enabled"), str("publicUrl"), obj("tunnel").str("providerId"),
        auth.getBoolean("bearerTokens"), auth.optBoolean("oauth"), auth.values("defaultPermissions"),
    )
}

internal fun validMcpOrigin(value: String): Boolean {
    val url = value.trim()
    if (url.isEmpty()) return true
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    val local = host in setOf("127.0.0.1", "[::1]", "localhost")
    return url.length <= 2048 && uri.port <= 65535 && uri.userInfo == null &&
        uri.query == null && uri.fragment == null && uri.rawPath in setOf("", "/") &&
        (uri.scheme.equals("https", true) || (local && uri.scheme.equals("http", true)))
}

internal fun McpGrant.tokenFields(label: String, expiry: Instant?): Json {
    require(label.trim().length in 1..100 && !label.contains('\u0000'))
    return fields().put("label", label.trim()).put("expiresAt", expiry?.toString())
}

internal fun mcpDecision(id: String, grant: McpGrant?): Json =
    (grant?.fields() ?: Json()).put("approvalId", id).put("decision", if (grant == null) "deny" else "approve")
