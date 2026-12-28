package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.VoiceEvents
import com.kevinzonda.paseo.core.protocol.VoiceQueue
import com.kevinzonda.paseo.core.protocol.VoiceState
import com.kevinzonda.paseo.core.protocol.allowsDictation
import com.kevinzonda.paseo.core.protocol.converse
import com.kevinzonda.paseo.feature.tools.*
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class VoiceEventsTest {
    private val events = VoiceEvents()
    private val closed = CompletableDeferred<Throwable>()
    private val modes = mutableListOf<Json>()
    private val sent = Channel<Pair<String, Json>>(Channel.UNLIMITED)
    private val states = Channel<VoiceState>(Channel.UNLIMITED)

    private fun mode(fields: Json): Json {
        modes += fields
        return json("accepted" to true, "enabled" to fields.getBoolean("enabled"),
            "agentId" to fields.str("agentId"))
    }

    private fun send(type: String, p: Json) { sent.trySend(type to p) }
    private fun update(state: VoiceState) { states.trySend(state) }

    @Test fun requiresExistingChatAndChecksVoiceSeparatelyFromDictation() {
        val voice = json("dictation" to json("enabled" to false), "voice" to json("enabled" to true))
        val info = json("capabilities" to json("voice" to voice))
        assertFalse(info.allowsVoice(""))
        assertTrue(info.allowsVoice("chat"))
        assertFalse(info.allowsDictation())
        val restricted = json("permissions" to org.json.JSONArray().put("workspace.read").put("hub.execute"))
        assertFalse(restricted.allowsVoice("chat"))
        assertFalse(restricted.allowsDictation())
        restricted.getJSONArray("permissions").put("workspace.write")
        assertTrue(restricted.allowsVoice("chat"))
        assertTrue(restricted.allowsDictation())
        voice.obj("voice").put("enabled", false)
        assertFalse(info.allowsVoice("chat"))
    }

    @Test fun groupsPlayInOrderAndIgnoreDuplicatesAndNonVoiceAudio() {
        val queue = VoiceQueue()
        val last = json("id" to "A:1", "isVoiceMode" to true, "groupId" to "A", "chunkIndex" to 1,
            "isLastChunk" to true)
        assertTrue(queue.add(json("id" to "ignore", "isVoiceMode" to false)).isEmpty())
        assertTrue(queue.add(last).isEmpty())
        assertTrue(queue.add(json("id" to "B", "isVoiceMode" to true)).isEmpty())
        val ready = queue.add(json("id" to "A:0", "isVoiceMode" to true, "groupId" to "A", "chunkIndex" to 0))
        assertEquals(listOf("A:0", "A:1", "B"), ready.map { it.str("id") })
        assertTrue(queue.add(last).isEmpty())
    }

    @Test fun rawSpeechClipUsesProviderRateAndPreservesPcmSamples() {
        val samples = byteArrayOf(1, 2, 3, 4)
        for ((format, rate) in mapOf("pcm" to 24000, "pcm;rate=22050" to 22050,
            "audio/pcm;rate=16000;bits=16" to 16000)) {
            val wav = ByteBuffer.wrap(voiceClip(format, samples)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(rate, wav.getInt(24))
            assertEquals(4, wav.getInt(40))
            assertArrayEquals(samples, wav.array().copyOfRange(44, 48))
        }
        assertSame(samples, voiceClip("mp3", samples))
    }

    @Test(timeout = 5000) fun voiceRoundtripAcknowledgesOnlyCompletedPlayback() = runBlocking {
        val started = Channel<String>(Channel.UNLIMITED)
        val finish = CompletableDeferred<Unit>()
        var released = false
        val job = launch {
            events.converse("agent", closed, ::mode, ::send, { emit ->
                try {
                    emit(byteArrayOf(5, 6))
                    awaitCancellation()
                } finally {
                    released = true
                }
            }, { p ->
                started.send(p.str("id"))
                if (p.str("id") == "a") finish.await() else awaitCancellation()
            }, ::update)
        }
        assertTrue(states.receive().connected)
        val (type, chunk) = sent.receive()
        assertEquals("voice_audio_chunk", type)
        assertEquals("audio/pcm;rate=16000;bits=16", chunk.str("format"))
        assertFalse(chunk.getBoolean("isLast"))
        assertArrayEquals(byteArrayOf(5, 6), chunk.str("audio").bytes64())
        events.accept("transcription_result", json("text" to "hello"))
        assertEquals("hello", states.receive().transcript)
        events.accept("audio_output", json("id" to "a", "isVoiceMode" to true))
        events.accept("audio_output", json("id" to "b", "isVoiceMode" to true))
        assertEquals("a", started.receive())
        assertTrue(sent.tryReceive().isFailure)
        finish.complete(Unit)
        val (ack, fields) = sent.receive()
        assertEquals("audio_played", ack)
        assertEquals("a", fields.str("id"))
        assertEquals("b", started.receive())
        events.interrupt()
        assertEquals("abort_request", sent.receive().first)
        job.cancelAndJoin()
        assertTrue(released)
        assertTrue(sent.tryReceive().isFailure)
        assertEquals(listOf(true, false), modes.map { it.getBoolean("enabled") })
        assertEquals("agent", modes.first().str("agentId"))
    }

    @Test(timeout = 5000) fun cancelDuringBootstrapWaitsForDisableWithoutOpeningMic() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val job = launch {
            events.converse("agent", closed, {
                ready.complete(Unit)
                resume.await()
                mode(it)
            }, ::send, { fail("microphone started after cancellation") }, {}, ::update)
        }
        ready.await()
        job.cancel()
        resume.complete(Unit)
        job.join()
        assertEquals(listOf(true, false), modes.map { it.getBoolean("enabled") })
    }

    @Test(timeout = 5000) fun detectedSpeechCancelsPlaybackWithoutAbortingTheNewTurn() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val job = launch {
            events.converse("agent", closed, ::mode, ::send, { awaitCancellation() }, {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }, ::update)
        }
        assertTrue(states.receive().connected)
        events.accept("audio_output", json("id" to "a", "isVoiceMode" to true))
        started.await()
        assertTrue(states.receive().playing)
        events.accept("voice_input_state", json("isSpeaking" to true))
        stopped.await()
        val active = states.receive()
        assertTrue(active.speaking)
        assertFalse(active.playing)
        job.cancelAndJoin()
        assertTrue(sent.tryReceive().isFailure)
    }

    @Test(timeout = 5000) fun decoderFailureRetiresTheChunkAndDisablesVoiceMode() = runBlocking {
        val result = runCatching {
            events.converse("agent", closed, ::mode, ::send, {
                events.accept("audio_output", json("id" to "a", "isVoiceMode" to true))
                awaitCancellation()
            }, { throw IOException("decoder") }, ::update)
        }
        assertEquals("decoder", result.exceptionOrNull()?.message)
        val (ack, fields) = sent.receive()
        assertEquals("audio_played", ack)
        assertEquals("a", fields.str("id"))
        assertEquals(listOf(true, false), modes.map { it.getBoolean("enabled") })
    }

    @Test(timeout = 5000) fun wrongAgentCannotStartMicrophone() = runBlocking {
        val result = runCatching {
            events.converse("agent", closed, { mode(it).put("agentId", "other") },
                ::send, { fail("wrong agent") }, {}, ::update)
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf(true, false), modes.map { it.getBoolean("enabled") })
    }

    @Test(timeout = 5000) fun disconnectCancelsCaptureAndDoesNotSendToAnotherHost() = runBlocking {
        var released = false
        val result = runCatching {
            events.converse("agent", closed, ::mode, ::send, {
                try {
                    closed.complete(IOException("offline"))
                    awaitCancellation()
                } finally {
                    released = true
                }
            }, {}, ::update)
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(released)
        assertEquals(1, modes.size)
    }
}
