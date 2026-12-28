package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.terminal.TerminalSlot
import com.kevinzonda.paseo.feature.terminal.handleTerminalExit
import org.junit.Assert.*
import org.junit.Test

class TerminalSlotTest {
    @Test
    fun replayBeforeSubscribeResumesKeepsOrderAcrossMoreThan64Chunks() {
        val delivered = mutableListOf<Pair<Int, Byte>>()
        val stream = TerminalSlot("t", { true }, { fail(it) }) { data, opcode ->
            delivered.add(opcode to data.single())
        }
        stream(5, byteArrayOf(0), 6)
        stream(2, byteArrayOf(0), 5)
        repeat(100) { stream(5, byteArrayOf(it.toByte()), 7) }
        stream(5, byteArrayOf(0), 8)
        assertTrue(delivered.isEmpty())
        stream.bind(5, "s")
        stream(2, byteArrayOf(99), 1)
        stream(5, byteArrayOf(22), 1)
        assertEquals(listOf(6) + List(100) { 7 } + listOf(8, 1), delivered.map { it.first })
        assertEquals(List(100) { it.toByte() }, delivered.subList(1, 101).map { it.second })
    }

    @Test
    fun overflowIsReportedBeforeAttachment() {
        var overflow = false
        val stream = TerminalSlot("t", { true }, { overflow = true }) { _, _ -> fail("Unbound slot") }
        val chunk = ByteArray(64 * 1024)
        repeat(256) { stream(255, chunk, 7) }
        assertFalse(overflow)
        stream(255, chunk, 7)
        assertTrue(overflow)
    }

    @Test
    fun observationFailureIsRetryableAndScopedToTheRightSubscription() {
        val ended = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val stream = TerminalSlot("t", { true }, { failures.add(it) }) { _, _ -> }
        fun exit(id: String, subscription: String, error: String?) {
            val payload = json("terminalId" to id, "subscriptionId" to subscription, "error" to error)
            handleTerminalExit(payload, stream) { ended.add(it) }
        }
        exit("t", "old", "stale")
        exit("t", "s", "early failure")
        assertTrue(failures.isEmpty())
        stream.bind(0, "s")
        exit("t", "old", "also stale")
        exit("other", "s", "other stream")
        exit("t", "s", "lost transport")
        exit("t", "", "legacy failure")
        assertEquals(listOf("early failure", "lost transport", "legacy failure"), failures)
        assertTrue(ended.isEmpty())
        exit("t", "s", null)
        assertEquals(listOf("t"), ended)
    }
}
