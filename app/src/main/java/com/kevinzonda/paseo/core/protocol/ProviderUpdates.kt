package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
