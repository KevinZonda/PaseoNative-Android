package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.ui
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

internal const val DICTATION_RATE = 16000
private const val FORMAT = "audio/pcm;rate=$DICTATION_RATE;bits=16"

internal fun Json.allowsDictation() = workspaceAllows("workspace.write") &&
    obj("capabilities").obj("voice").obj("dictation").optBoolean("enabled", true)

internal fun TextFieldValue.insertDictation(text: String) = TextFieldValue(
    this.text.replaceRange(selection.min, selection.max, text),
    TextRange(selection.min + text.length),
)

internal class DictationTake(val original: TextFieldValue) {
    val stop = CompletableDeferred<Unit>()
    var processing by mutableStateOf(false)
        private set

    // Both user completion and the recording time limit end microphone capture.
    // Change state synchronously so an immediate ON_STOP sees the finished take.
    fun finish() {
        processing = true
        stop.complete(Unit)
    }

    suspend fun awaitForeground(states: StateFlow<Lifecycle.State>) {
        states.first { it.isAtLeast(Lifecycle.State.STARTED) }
    }
}

// Dictation responses use a stream id, not the request id of a one-shot RPC.
internal class DictationEvents {
    private val streams = ConcurrentHashMap<String, Channel<Pair<String, Json>>>()

    fun accept(type: String, payload: Json) {
        val stream = streams[payload.str("dictationId")] ?: return
        if (stream.trySend(type to payload).isFailure)
            stream.close(IOException(ui("语音输入失败")))
    }

    suspend fun transcribe(
        closed: Deferred<Throwable>,
        send: (String, Json) -> Unit,
        partial: (String) -> Unit,
        capture: suspend ((ByteArray) -> Unit) -> Unit,
    ): String {
        val id = uuid()
        val events = Channel<Pair<String, Json>>(Channel.BUFFERED)
        streams[id] = events
        fun sendMessage(type: String, vararg fields: Pair<String, Any?>) =
            send(type, json("dictationId" to id, *fields))
        var completed = false
        try {
            return coroutineScope {
                val disconnect = launch { events.close(closed.await()) }
                var timeout = 10_000L
                var started = false
                val finishing = AtomicBoolean()
                var result: String? = null
                sendMessage("dictation_stream_start", "format" to FORMAT)
                while (result == null) {
                    val (type, p) = withTimeoutOrNull(timeout) { events.receive() }
                        ?: throw IOException(ui("语音输入超时，请重试"))
                    when (type) {
                        "dictation_stream_error" -> throw IOException(p.str("error", ui("语音输入失败")))
                        "dictation_stream_ack" -> if (!started && p.optInt("ackSeq") == -1) {
                            // The host acknowledges start before loading its speech model.
                            started = true
                            timeout = 30_000L
                            launch {
                                var seq = 0
                                capture { pcm ->
                                    sendMessage("dictation_stream_chunk", "format" to FORMAT,
                                        "seq" to seq++, "audio" to pcm.b64())
                                }
                                ensureActive()
                                if (seq == 0) throw IOException(ui("未录到声音，请重试"))
                                finishing.set(true)
                                sendMessage("dictation_stream_finish", "finalSeq" to seq - 1)
                            }
                        }
                        "dictation_stream_partial" -> partial(p.str("text"))
                        "dictation_stream_finish_accepted" -> if (finishing.get()) {
                            timeout = p.optLong("timeoutMs").coerceIn(25_000L, 300_000L) + 5_000L
                        }
                        "dictation_stream_final" -> if (finishing.get()) {
                            completed = true
                            result = p.str("text").trim().ifEmpty { throw IOException(ui("未识别到语音，请重试")) }
                        }
                    }
                }
                disconnect.cancel()
                result
            }
        } finally {
            streams.remove(id)
            events.cancel()
            // coroutineScope joins the recorder first, so no chunk can follow cancel.
            if (!completed) runCatching { sendMessage("dictation_stream_cancel") }
        }
    }
}
