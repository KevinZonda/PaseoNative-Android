package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.composer.CreationProgress
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal fun CreationProgress.query(subscribe: Boolean) =
    json("kind" to kind, "idempotencyKey" to key, "subscribe" to subscribe)

internal class InterruptedCreation(
    private val progress: CreationProgress,
    private val server: String,
    private val workspace: String,
    cause: Exception,
) : IOException(ui("创建结果待确认，尚未重发"), cause) {
    // Only save the lookup information. The draft already owns its text and attachments.
    fun marker(host: String, draft: String) = json(
        "host" to host, "server" to server, "draft" to draft,
        "workspace" to workspace, "kind" to progress.kind, "key" to progress.key,
        "revision" to (progress.latest.value?.optLong("revision", -1) ?: -1L),
    )
}

internal fun Json.recoveryProgress(host: String, info: Json, draft: String, workspace: String): CreationProgress? {
    if (host.isBlank() || host != str("host") || draft.isBlank() || draft != str("draft") ||
        str("server").isBlank() || str("server") != info.str("serverId") ||
        !info.obj("features").optBoolean("creationLifecycle") || !info.hostAllows("workspace.read")
    ) return null
    val key = str("key")
    when (str("kind")) {
        "agent" -> if (key != draft || workspace.isBlank() || workspace != str("workspace")) return null
        "workspace" -> if (!key.startsWith("workspace/") || key.length <= "workspace/".length) return null
        else -> return null
    }
    return CreationProgress(str("kind"), key)
}

internal fun CreationProgress.recovered(snapshot: Json, marker: Json): Json? {
    if (snapshot.optLong("revision", -1) < marker.optLong("revision", -1)) return null
    val result = completed(snapshot) ?: return null
    if (kind == "workspace") return result.takeIf { it.cwd.isNotBlank() }
    val workspace = marker.str("workspace")
    return result.takeIf {
        workspace.isNotBlank() && it.str("workspaceId") == workspace &&
            snapshot.str("workspaceId") == workspace && it.str("archivedAt").isBlank()
    }
}

// Register first. A progress event can arrive before the initial snapshot or carry a newer revision.
internal suspend fun Daemon.observeInterruptedCreation(progress: CreationProgress, info: Json): Json? {
    val subscribe = info.obj("features").optBoolean("ownedSubscriptions")
    if (!creating.compareAndSet(null, progress)) return null
    var subscription: String? = null
    try {
        val reply = withContext(NonCancellable) {
            rpc("creation.subscribe.request", progress.query(subscribe), 10000)
                .also { subscription = it.str("subscriptionId") }
        }
        currentCoroutineContext().ensureActive()
        reply.optJSONObject("snapshot")?.let(progress::update)
        if (progress.latest.value == null || subscription.isNullOrBlank()) return progress.latest.value
        return withTimeoutOrNull(120000) {
            progress.latest.first { snapshot ->
                snapshot != null && (snapshot.optBoolean("outcomeUnknown") ||
                    snapshot.str("phase") in listOf("failed", "completed"))
            }
        }
    } finally {
        creating.compareAndSet(progress, null)
        release(subscription)
    }
}
