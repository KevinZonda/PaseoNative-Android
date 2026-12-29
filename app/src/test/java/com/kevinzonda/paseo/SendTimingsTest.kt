package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.feature.tools.SendTimings
import org.junit.Assert.*
import org.junit.Test

class SendTimingsTest {
    private var now = 0L
    private val recorded = mutableListOf<Triple<LogStep, Long, Long>>()
    private val timings = SendTimings({ now * 1_000_000 }) { step, number, ms ->
        recorded.add(Triple(step, number, ms))
    }

    private fun begin(key: String = "key") = timings.begin(key, now * 1_000_000, "host", "agent")
    private fun event(
        type: String, seq: Long, key: String = "", text: String = "chunk",
        host: String = "host", agent: String = "agent", turn: String = "turn", epoch: String = "epoch",
    ) = timings.event(host, json(
        "agentId" to agent, "epoch" to epoch, "seq" to seq,
        "event" to json("type" to "timeline", "turnId" to turn,
            "item" to json("type" to type, "clientMessageId" to key, "text" to text)),
    ))

    @Test fun firstLayoutAndResponseCanPrecedeReceipt() {
        now = 15
        val attempt = begin()
        now = 17
        timings.visible("key")
        now = 29
        attempt.written()
        event("user_message", 2, "key")
        now = 44
        event("assistant_message", 3)
        event("assistant_message", 4)
        timings.visible("key")
        now = 65
        attempt.receipt()
        assertNull(timings.attempt("key"))
        assertEquals(listOf(
            Triple(LogStep.SendTap, 1L, 0L),
            Triple(LogStep.SendVisible, 1L, 2L),
            Triple(LogStep.SendWritten, 1L, 14L),
            Triple(LogStep.SendFirstReply, 1L, 29L),
            Triple(LogStep.SendReceipt, 1L, 50L),
        ), recorded)
    }

    @Test fun requireMatchingEchoAndSubsequentAssistantTextInSameTurn() {
        begin().receipt()
        event("assistant_message", 1)
        event("user_message", 2, "key", host = "other")
        event("assistant_message", 3)
        event("user_message", 4, "key")
        event("assistant_message", 3)
        event("assistant_message", 5, host = "other")
        event("assistant_message", 5, agent = "other")
        event("assistant_message", 5, epoch = "other")
        event("assistant_message", 5, turn = "other")
        event("assistant_message", 5, text = " ")
        event("reasoning", 6)
        event("tool_call", 7)
        assertEquals(2, recorded.size)
        event("assistant_message", 8)
        assertEquals(LogStep.SendFirstReply, recorded.last().first)
    }

    @Test fun anotherPromptInSameTurnTakesOwnership() {
        begin("a")
        event("user_message", 1, "a")
        begin("b")
        event("user_message", 2, "b")
        event("assistant_message", 3)
        assertEquals(2L, recorded.single { it.first == LogStep.SendFirstReply }.second)
    }

    @Test fun previousAttemptsCannotCompleteOrCancelRetry() {
        val original = begin()
        original.cancel()
        val retry = begin()
        original.written()
        original.receipt()
        original.cancel()
        assertSame(retry, timings.attempt("key"))
        retry.written()
        timings.clear()
        retry.receipt()
        assertEquals(listOf(LogStep.SendTap, LogStep.SendTap, LogStep.SendWritten), recorded.map { it.first })
        assertEquals(2L, recorded.last().second)
    }

    @Test fun incompleteSamplesAreBoundedAndNeverReportedAsFresh() {
        repeat(17) { begin("key$it") }
        assertNull(timings.attempt("key0"))
        now = 300_001
        timings.visible("key16")
        assertNull(timings.attempt("key16"))
        assertTrue(recorded.all { it.first == LogStep.SendTap })
    }
}
