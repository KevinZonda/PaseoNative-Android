package com.kevinzonda.paseo.feature.provider

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class ProviderAccess(info: Json) {
    private val features = info.obj("features")
    private val read = info.hostAllows("daemon.read")
    val refresh = read || info.hostAllows("hub.execute")
    val usage = read && features.optBoolean("providerUsageList")
    val inspect = read && features.optBoolean("providerInstallation")
    val observe = inspect && features.optBoolean("ownedSubscriptions")
    val manage = observe && info.hostAllows("daemon.manage")
}

internal fun Json.requiredProviderSecret(): Json? =
    visibleProviderFields(rows("fields"), obj("values")).firstOrNull {
        it.str("type") == "secret" && it.optBoolean("required") && !obj("secretStatus").optBoolean(it.str("key"))
    }

internal suspend fun Daemon.refreshProviderSnapshot(cwd: String? = null) {
    val result = rpc("refresh_providers_snapshot_request", json("cwd" to cwd?.takeIf { it.isNotBlank() }), 90000)
    check(result.optBoolean("acknowledged")) { ui("主机未确认刷新提供方") }
}

internal data class ProviderUpdate(
    val operation: Json,
    val output: String = "",
    val truncated: Boolean = false,
) {
    val running get() = operation.str("status") == "running"

    companion object {
        private const val maxChars = 32768

        fun apply(previous: ProviderUpdate?, event: Json): ProviderUpdate? {
            val cleared = event.str("operationId")
            if (cleared.isNotEmpty()) return previous?.takeUnless { it.operation.id == cleared }
            val operation = event.obj("operation")
            if (operation.id.isBlank()) return previous
            val prior = previous?.takeIf { it.operation.id == operation.id }
            if (prior != null && !prior.running) return prior
            val text = prior?.output.orEmpty() + event.rows("output").joinToString("") { it.optString("text") }
            return ProviderUpdate(operation, text.takeLast(maxChars),
                prior?.truncated == true || event.optBoolean("truncated") || text.length > maxChars)
        }
    }
}

/** Attach before subscribing so immediate output cannot overtake the retained snapshot. */
internal class ProviderUpdateEvents {
    private val listeners = CopyOnWriteArraySet<(String, Json) -> Unit>()

    fun emit(type: String, payload: Json) = listeners.forEach { it(type, payload) }

    suspend fun observe(
        provider: String,
        subscribe: suspend () -> Json,
        release: (String) -> Unit,
        render: (ProviderUpdate?) -> Unit,
    ) {
        val queue = Channel<Json>(Channel.UNLIMITED)
        val listener: (String, Json) -> Unit = { _, p ->
            if (p.str("provider") == provider) queue.trySend(p)
        }
        listeners.add(listener)
        var id = ""
        try {
            val initial = withContext(NonCancellable) {
                subscribe().also { id = it.str("subscriptionId") }
            }
            currentCoroutineContext().ensureActive()
            check(initial.str("provider") == provider && id.isNotBlank()) { ui("无法订阅提供方更新") }
            var state = ProviderUpdate.apply(null, initial.obj("update"))
            render(state)
            for (p in queue) {
                if (p.str("subscriptionId") != id) continue
                state = ProviderUpdate.apply(state, p)
                render(state)
            }
        } finally {
            listeners.remove(listener)
            queue.cancel()
            if (id.isNotEmpty()) release(id)
        }
    }
}

internal fun Json.providerAmounts(): String {
    val unit = when (str("unit")) {
        "usd" -> " USD"
        "credits" -> ui(" 积分")
        "requests" -> ui(" 次请求")
        "tokens" -> " tokens"
        else -> "%"
    }
    val suffix = if (has("unit")) "" else "Pct"
    fun amount(key: String) = (opt(key + suffix) as? Number)?.let { "$it$unit" }
    return listOfNotNull(
        amount("used")?.let { ui("已用 {0}", it) },
        amount("remaining")?.let { ui("剩余 {0}", it) },
        amount("limit")?.let { ui("上限 {0}", it) },
        str("resetsAt").takeIf { it.isNotEmpty() }?.let { ui("重置时间 {0}", it) },
    ).joinToString(ui("，"))
}
