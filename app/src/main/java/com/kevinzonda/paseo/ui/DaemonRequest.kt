package com.kevinzonda.paseo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** Results may survive a reconnect on this host. An error belongs only to the socket that failed. */
@Composable
fun <T : Any> Request(
    m: PaseoModel,
    vararg keys: Any?,
    hold: Boolean = false,
    resultSpacing: Dp = 0.dp,
    load: suspend (Daemon) -> T,
    body: @Composable (T) -> Unit,
) {
    RequestContent(m.daemon, m.active?.uid, { m.status }, keys, hold, resultSpacing, load, body)
}

/** A connected panel belongs to a specific socket. Never reuse its data for a replacement. */
@Composable
internal fun <T : Any> Request(
    client: Daemon,
    vararg keys: Any?,
    resultSpacing: Dp = 0.dp,
    load: suspend (Daemon) -> T,
    body: @Composable (T) -> Unit,
) {
    RequestContent(client, client, { "" }, keys, false, resultSpacing, load, body)
}

@Composable
private fun <T : Any> RequestContent(
    client: Daemon?,
    owner: Any?,
    offlineStatus: () -> String,
    keys: Array<out Any?>,
    hold: Boolean,
    resultSpacing: Dp,
    load: suspend (Daemon) -> T,
    body: @Composable (T) -> Unit,
) {
    var value by remember(*keys, owner) { mutableStateOf<T?>(null) }
    var message by remember(*keys, client) { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(client, *keys, retry) {
        if (hold && value != null) return@LaunchedEffect
        val c = client ?: return@LaunchedEffect
        message = ""
        try {
            val result = load(c)
            ensureActive()
            value = result
        } catch (e: Exception) {
            if (e !is CancellationException) message = e.message ?: ui("加载失败")
        }
    }
    val result = value
    when {
        message.isNotBlank() -> Line(I.Refresh, ui("重试"), message) { retry++ }
        result == null && client == null -> Hint(offlineStatus(), Modifier.padding(18.dp))
        result == null ->
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Spinner(Modifier.size(26.dp), strokeWidth = 2.dp)
            }
        else -> LoadedResult(resultSpacing) { body(result) }
    }
}
