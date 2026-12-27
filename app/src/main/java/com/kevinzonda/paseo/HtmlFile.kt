package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

internal fun htmlFileChanged(previous: Json, next: Json): Boolean {
    if (next.str("status") == "error") return false
    if (next.str("status") == "missing") return true
    val revision = previous.str("revision")
    if (revision.isNotEmpty() && next.str("revision").isNotEmpty())
        return revision != next.str("revision")
    return previous.str("modifiedAt").isNotEmpty() && next.str("modifiedAt").isNotEmpty() &&
        previous.str("modifiedAt") != next.str("modifiedAt")
}

// Subscribe before consuming updates. Newer hosts assign the id in the response and
// may send an update immediately afterwards, before the suspended caller resumes.
internal suspend fun Daemon.observeHtmlFile(
    cwd: String, path: String, current: Json?, changed: () -> Unit,
) {
    val updates = Channel<Json>(64, BufferOverflow.DROP_OLDEST)
    var subscription: String? = null
    fileEvents.add(updates)
    try {
        val reply = withContext(NonCancellable) {
            rpc("fs.file.subscribe.request",
                json("cwd" to cwd, "path" to path), timeout = 8000)
        }
        subscription = reply.str("subscriptionId").ifBlank { return }
        currentCoroutineContext().ensureActive()
        var previous = reply.obj("initial")
        if (previous.str("status") == "error") return
        if (current != null && htmlFileChanged(current, previous)) changed()
        for (event in updates) {
            if (event.str("subscriptionId") != subscription) continue
            val next = event.obj("version")
            if (previous.str("status") == "missing" || htmlFileChanged(previous, next)) changed()
            previous = next
        }
    } finally {
        fileEvents.remove(updates)
        updates.close()
        release(subscription)
    }
}

@Composable
internal fun WatchHtmlFile(
    client: Daemon?, cwd: String, path: String, current: Json? = null, reload: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(current)
    val refresh by rememberUpdatedState(reload)
    val active = LocalPageActive.current
    LaunchedEffect(client, cwd, path, lifecycle, active) {
        if (client == null || !active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var pending: Job? = null
            try {
                client.observeHtmlFile(cwd, path, latest) {
                    pending?.cancel()
                    pending = launch {
                        delay(250)
                        refresh()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // The socket may close between entering STARTED and requesting the watch.
            } catch (_: java.io.IOException) {
                // Older hosts may only support explicit refresh.
            }
        }
    }
}
