package com.kevinzonda.paseo

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.DictationEvents
import com.kevinzonda.paseo.feature.composer.DictationTake
import com.kevinzonda.paseo.feature.composer.allowsDictation
import com.kevinzonda.paseo.feature.composer.insertDictation
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class DictationTest {
    private val events = DictationEvents()
    private val closed = CompletableDeferred<Throwable>()
    private val sent = mutableListOf<Pair<String, Json>>()

    private fun reply(kind: String, vararg fields: Pair<String, Any?>) {
        val id = sent.first().second.str("dictationId")
        events.accept("dictation_stream_$kind", json("dictationId" to id, *fields))
    }

    private fun send(type: String, payload: Json) {
        sent += type to payload
        if (type == "dictation_stream_start") reply("ack", "ackSeq" to -1)
    }

    @Test fun gateUsesDictationInsteadOfVoiceAndSupportsOlderHosts() {
        assertTrue(json().allowsDictation())
        val voice = json("voice" to json("enabled" to true), "dictation" to json("enabled" to false))
        assertFalse(json("capabilities" to json("voice" to voice)).allowsDictation())
    }

    @Test fun insertsAtCaretAndReplacesReversedSelection() {
        val draft = TextFieldValue("前后", TextRange(1)).insertDictation("中")
        assertEquals("前中后", draft.text)
        assertEquals(TextRange(2), draft.selection)
        val replacement = draft.copy(selection = TextRange(2, 1)).insertDictation("hello")
        assertEquals("前hello后", replacement.text)
        assertEquals(TextRange(6), replacement.selection)
    }

    @Test(timeout = 3000) fun finishedTakeWaitsForForegroundWithoutReopeningMic() = runBlocking {
        val take = DictationTake(TextFieldValue("前后", TextRange(1)))
        val states = MutableStateFlow(Lifecycle.State.CREATED)
        assertFalse(take.processing)
        take.finish()
        assertTrue(take.stop.isCompleted)
        assertTrue(take.processing)
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            take.awaitForeground(states)
            take.original.insertDictation("中")
        }
        assertFalse(result.isCompleted)
        states.value = Lifecycle.State.STARTED
        assertEquals("前中后", result.await().text)
        assertFalse(DictationTake(take.original).stop.isCompleted)
    }

    @Test(timeout = 3000) fun streamsInSequenceAndOnlyReturnsMatchingFinalText() = runBlocking {
        val previews = mutableListOf<String>()
        val text = events.transcribe(closed, { type, p ->
            send(type, p)
            when (type) {
                "dictation_stream_chunk" -> reply("ack", "ackSeq" to p.getInt("seq"))
                "dictation_stream_finish" -> {
                    reply("finish_accepted", "timeoutMs" to 45000)
                    events.accept("dictation_stream_final", json("dictationId" to "old", "text" to "stale"))
                    reply("partial", "text" to "hel")
                    reply("final", "text" to " hello ")
                }
            }
        }, { previews += it }) { emit ->
            emit(byteArrayOf(0, 1))
            emit(byteArrayOf(2, 3))
        }
        assertEquals("hello", text)
        assertEquals(listOf("hel"), previews)
        assertEquals(listOf("start", "chunk", "chunk", "finish"), sent.map { it.first.removePrefix("dictation_stream_") })
        assertEquals(1, sent.map { it.second.getString("dictationId") }.distinct().size)
        assertTrue(sent.take(3).all { it.second.str("format") == "audio/pcm;rate=16000;bits=16" })
        assertEquals(0, sent[1].second.getInt("seq"))
        assertEquals(1, sent[2].second.getInt("seq"))
        assertArrayEquals(byteArrayOf(0, 1), sent[1].second.str("audio").bytes64())
        assertEquals(1, sent.last().second.getInt("finalSeq"))
    }

    @Test(timeout = 3000) fun rejectedStartNeverOpensMic() = runBlocking {
        val failure = runCatching {
            events.transcribe(closed, { type, p ->
                sent += type to p
                if (type == "dictation_stream_start") reply("error", "error" to "disabled")
            }, {}) { fail("recording before acknowledgement") }
        }.exceptionOrNull()
        assertEquals("disabled", failure?.message)
        assertEquals("dictation_stream_cancel", sent.last().first)
    }

    @Test(timeout = 3000) fun disconnectStopsRecorderBeforeCancel() = runBlocking {
        var released = false
        val failure = runCatching {
            events.transcribe(closed, { type, p ->
                if (type == "dictation_stream_cancel") assertTrue(released)
                send(type, p)
            }, {}) { emit ->
                try {
                    emit(byteArrayOf(0, 1))
                    closed.complete(IOException("offline"))
                    awaitCancellation()
                } finally {
                    released = true
                }
            }
        }.exceptionOrNull()
        assertEquals("offline", failure?.message)
        assertEquals("dictation_stream_cancel", sent.last().first)
        assertTrue(released)
    }

    @Test(timeout = 3000) fun userCancelSendsNoFinish() = runBlocking {
        val recording = CompletableDeferred<Unit>()
        val job = launch {
            events.transcribe(closed, ::send, {}) {
                recording.complete(Unit)
                awaitCancellation()
            }
        }
        recording.await()
        job.cancelAndJoin()
        assertEquals(listOf("dictation_stream_start", "dictation_stream_cancel"), sent.map { it.first })
    }
}
