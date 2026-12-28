package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.converse
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.ui
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Json.allowsVoice(agentId: String) = agentId.isNotBlank() && workspaceAllows("workspace.write") &&
    obj("capabilities").obj("voice").obj("voice").optBoolean("enabled", true)

internal data class VoiceState(
    val connected: Boolean = false,
    val speaking: Boolean = false,
    val playing: Boolean = false,
    val transcript: String = "",
)

// The daemon can prefetch subsequent utterances before the first one is played.
internal class VoiceQueue {
    private class Group {
        var next = 0
        var last: Int? = null
        val parts = mutableMapOf<Int, Json>()
    }
    private val groups = linkedMapOf<String, Group>()
    private val seen = linkedSetOf<String>()

    fun add(p: Json): List<Json> {
        val id = p.str("id")
        if (!p.optBoolean("isVoiceMode") || id.isBlank() || !seen.add(id)) return emptyList()
        if (seen.size > 512) seen.remove(seen.first())
        val group = groups.getOrPut(p.str("groupId", id)) { Group() }
        val index = p.optInt("chunkIndex", 0)
        if (index < group.next) return emptyList()
        group.parts[index] = p
        if (p.optBoolean("isLastChunk", !p.has("chunkIndex"))) group.last = index
        check(groups.size <= 32 && group.parts.size <= 64) { ui("语音播放队列已满") }
        val ready = mutableListOf<Json>()
        while (groups.isNotEmpty()) {
            val first = groups.entries.first()
            val current = first.value
            ready += current.parts.remove(current.next) ?: break
            if (current.next++ == current.last) groups.remove(first.key)
        }
        return ready
    }

    fun clear() = groups.clear()
}

// Voice has no stream id. Keep ownership on the original socket through disable,
// including a cancellation while the host is still bootstrapping the agent.
internal class VoiceEvents {
    private val owner = Mutex()
    private val inbox = AtomicReference<Channel<Pair<String, Json>>?>()

    fun accept(type: String, p: Json) {
        val channel = inbox.get() ?: return
        when (type) {
            "audio_output" -> if (!p.optBoolean("isVoiceMode")) return
            "activity_log" -> if (p.str("type") != "error" || p.has("subscriptionId")) return
            "voice_input_state", "transcription_result" -> Unit
            else -> return
        }
        if (channel.trySend(type to p).isFailure) channel.close(IOException(ui("语音播放队列已满")))
    }

    fun interrupt() {
        inbox.get()?.trySend("interrupt" to Json())
    }

    suspend fun converse(
        agentId: String,
        closed: Deferred<Throwable>,
        mode: suspend (Json) -> Json,
        send: (String, Json) -> Unit,
        capture: suspend ((ByteArray) -> Unit) -> Unit,
        play: suspend (Json) -> Unit,
        update: (VoiceState) -> Unit,
    ) = owner.withLock {
        require(agentId.isNotBlank())
        currentCoroutineContext().ensureActive()
        if (closed.isCompleted) throw IOException(ui("连接已断开"))
        val channel = Channel<Pair<String, Json>>(32)
        try {
            val response = withContext(NonCancellable) {
                mode(json("enabled" to true, "agentId" to agentId))
            }
            check(response.optBoolean("accepted") && response.optBoolean("enabled") &&
                response.str("agentId") == agentId) { response.str("error", ui("主机未开启语音对话")) }
            currentCoroutineContext().ensureActive()
            inbox.set(channel)
            coroutineScope {
                var state = VoiceState(connected = true)
                fun publish(value: VoiceState) {
                    state = value
                    update(value)
                }
                publish(state)
                launch { throw IOException(ui("连接已断开"), closed.await()) }
                launch {
                    capture { pcm ->
                        send("voice_audio_chunk", json("audio" to pcm.b64(),
                            "format" to "audio/pcm;rate=16000;bits=16", "isLast" to false))
                    }
                }
                val queue = VoiceQueue()
                val playback = mutableListOf<Job>()
                fun silence() {
                    queue.clear()
                    playback.forEach { it.cancel() }
                    playback.clear()
                }
                for ((type, p) in channel) when (type) {
                    "interrupt" -> {
                        silence()
                        send("abort_request", Json())
                        publish(state.copy(playing = false))
                    }
                    "voice_input_state" -> {
                        val speaking = p.optBoolean("isSpeaking")
                        // VoiceSession already interrupts the agent on speech onset.
                        if (speaking) silence()
                        publish(state.copy(speaking = speaking, playing = !speaking && state.playing))
                    }
                    "transcription_result" -> publish(state.copy(transcript = p.str("text")))
                    "activity_log" -> throw IOException(p.str("content", ui("语音对话失败")))
                    "audio_output" -> for (part in queue.add(p)) {
                        playback.removeAll { it.isCompleted }
                        check(playback.size < 32) { ui("语音播放队列已满") }
                        val previous = playback.lastOrNull()
                        playback += launch {
                            previous?.join()
                            ensureActive()
                            publish(state.copy(playing = true))
                            try {
                                play(part)
                            } finally {
                                // A failed decoder also retires this chunk on the host.
                                // Interruptions cancel the queue, so they need no ack.
                                if (isActive) {
                                    send("audio_played", json("id" to part.str("id")))
                                    publish(state.copy(playing = false))
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            inbox.compareAndSet(channel, null)
            channel.cancel()
            if (!closed.isCompleted) withContext(NonCancellable) {
                val reply = mode(json("enabled" to false))
                check(reply.optBoolean("accepted") && !reply.optBoolean("enabled")) {
                    reply.str("error", ui("无法关闭语音对话"))
                }
            }
        }
    }
}
