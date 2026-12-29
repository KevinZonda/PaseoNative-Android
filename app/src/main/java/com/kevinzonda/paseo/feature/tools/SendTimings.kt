package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str

// Only a process-local number and elapsed milliseconds cross the journal boundary.
// Socket writes, receipts, first layout and the agent stream can arrive in any order.
internal class SendTimings(
    private val now: () -> Long = System::nanoTime,
    private val report: (LogStep, Long, Long) -> Unit,
) {
    private val pending = linkedMapOf<String, Attempt>()
    private var serial = 0L

    internal inner class Attempt(
        val key: String, val started: Long, val host: String, val agent: String, val number: Long,
    ) {
        val seen = java.util.EnumSet.noneOf(LogStep::class.java)
        var turn = ""
        var epoch = ""
        var seq = -1L

        fun written() = mark(this, LogStep.SendWritten)
        fun receipt() = mark(this, LogStep.SendReceipt)
        fun cancel() = synchronized(this@SendTimings) { pending.remove(key, this) }
    }

    @Synchronized
    fun begin(key: String, started: Long, host: String, agent: String): Attempt {
        pending.remove(key)
        if (pending.size >= 16) pending.remove(pending.keys.first())
        val attempt = Attempt(key, started, host, agent, ++serial)
        pending[key] = attempt
        report(LogStep.SendTap, serial, 0L)
        return attempt
    }

    @Synchronized fun attempt(key: String) = pending[key]
    @Synchronized fun clear() = pending.clear()

    fun visible(key: String) = attempt(key)?.let { mark(it, LogStep.SendVisible) }

    @Synchronized
    private fun mark(attempt: Attempt, step: LogStep) {
        if (pending[attempt.key] !== attempt || !attempt.seen.add(step)) return
        val elapsed = (now() - attempt.started) / 1_000_000
        if (elapsed in 0..300_000) report(step, attempt.number, elapsed)
        if (elapsed > 300_000 || attempt.seen.size == 4) attempt.cancel()
    }

    @Synchronized
    fun event(host: String, payload: Json) {
        if (pending.isEmpty()) return
        val event = payload.optJSONObject("event") ?: return
        if (event.str("type") != "timeline") return
        val item = event.optJSONObject("item") ?: return
        val turn = event.str("turnId")
        if (turn.isBlank()) return
        val agent = payload.str("agentId")
        val epoch = payload.str("epoch")
        val seq = payload.optLong("seq", -1)
        when (item.str("type")) {
            "user_message" -> {
                val key = item.str("clientMessageId").ifEmpty { item.str("messageId") }
                val attempt = pending[key]?.takeIf { it.host == host && it.agent == agent }
                // A follow-up from any device in this turn takes ownership of subsequent replies.
                for (prior in pending.values) {
                    if (prior.host == host && prior.agent == agent && prior.epoch == epoch &&
                        prior.turn == turn && prior.seq < seq && prior !== attempt) prior.turn = ""
                }
                if (attempt == null || attempt.seq >= seq) return
                attempt.turn = turn
                attempt.epoch = epoch
                attempt.seq = seq
            }
            "assistant_message" -> {
                if (item.str("text").isBlank()) return
                val attempt = pending.values.firstOrNull {
                    it.host == host && it.agent == agent && it.epoch == epoch && it.turn == turn && it.seq < seq
                } ?: return
                mark(attempt, LogStep.SendFirstReply)
            }
        }
    }
}
