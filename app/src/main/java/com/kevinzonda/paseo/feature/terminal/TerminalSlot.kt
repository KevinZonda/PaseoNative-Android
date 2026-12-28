package com.kevinzonda.paseo.feature.terminal

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str

/** An observation error only closes the stream. The process may still be running. */
internal fun handleTerminalExit(payload: Json, stream: TerminalSlot?, exited: (String) -> Unit) {
    val terminal = payload.str("terminalId")
    val error = payload.str("error")
    if (error.isEmpty()) exited(terminal)
    else stream?.streamError(terminal, payload.str("subscriptionId"), error)
}

/** Frames and observation errors may arrive before the subscribe RPC resumes. */
internal class TerminalSlot(
    private val terminalId: String,
    private val current: () -> Boolean,
    private val fail: (String) -> Unit,
    private val display: (ByteArray, Int) -> Unit,
) {
    private var slot = -1
    private var subscription = ""
    private val earlyErrors = mutableMapOf<String, String>()
    private val early = mutableListOf<Triple<Int, ByteArray, Int>>()
    private var remaining = 16 * 1024 * 1024

    fun streamError(terminal: String, source: String, error: String) {
        if (!current() || terminal != terminalId) return
        if (slot < 0) earlyErrors[source] = error
        else if (source.isEmpty() || source == subscription) fail(error)
    }

    operator fun invoke(index: Int, bytes: ByteArray, opcode: Int) {
        if (!current()) return
        if (slot == index) display(bytes, opcode)
        else if (slot < 0) {
            // Reject the whole replay on overflow. Dropping a chunk may lose an ANSI
            // sequence, a UTF-8 continuation or the end marker that unlocks input.
            if (bytes.size > remaining || early.size >= 16384) return fail("")
            remaining -= bytes.size
            early.add(Triple(index, bytes, opcode))
        }
    }

    fun bind(index: Int, subscriptionId: String) {
        require(index in 0..255)
        slot = index
        subscription = subscriptionId
        val error = earlyErrors[subscription] ?: earlyErrors[""]
        earlyErrors.clear()
        if (error != null) return fail(error)
        for ((source, bytes, opcode) in early) if (source == slot) display(bytes, opcode)
        early.clear()
    }
}
