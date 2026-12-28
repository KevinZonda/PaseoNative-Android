package com.kevinzonda.paseo.feature.files

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.protocol.observeHtmlFile
import com.kevinzonda.paseo.navigation.LocalPageActive
import kotlinx.coroutines.*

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
