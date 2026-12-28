package com.kevinzonda.paseo.feature.host

import androidx.compose.runtime.*
import com.kevinzonda.paseo.feature.composer.RequestTimeout
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException

// Keep pending writes and their results on the host, independent of any sheet or active tab.
internal class HostWrite<T : Any>(val target: String) {
    var value by mutableStateOf<T?>(null)
        private set
    var problem by mutableStateOf("")
        private set
    val pending get() = value == null && problem.isEmpty()
    val status get() = when {
        pending -> ui("处理中…")
        problem.isNotEmpty() -> problem
        else -> ui("已完成")
    }

    suspend fun submit(
        unconfirmed: String,
        failure: String,
        disconnected: () -> Boolean,
        send: suspend () -> T,
    ) {
        try {
            value = send()
        } catch (e: CancellationException) {
            problem = unconfirmed
            throw e
        } catch (e: Exception) {
            problem = if (e is RequestTimeout || disconnected()) unconfirmed
                else e.message.orEmpty().take(260).ifBlank { failure }
        }
    }
}
