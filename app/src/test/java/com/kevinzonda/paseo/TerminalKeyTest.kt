package com.kevinzonda.paseo

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalKeyTest {
    @Test fun enterSubmitsOnlyTheDisplayedDraftAndClearsItOnce() {
        var draft = "pwd"
        val sent = mutableListOf<String>()
        fun enter(displayed: String, connected: Boolean = true) {
            sendTerminalKey("\r", displayed, draft, {
                if (connected) sent.add(it)
                connected
            }) { draft = "" }
        }
        enter("ls")
        enter("pwd", connected = false)
        assertEquals("pwd", draft)
        enter("pwd")
        enter("pwd")
        enter("")
        assertEquals("", draft)
        assertEquals(listOf("pwd\r"), sent)
    }

    @Test fun directEnterAndOtherKeysDoNotConsumeTheDraft() {
        val sent = mutableListOf<String>()
        sendTerminalKey("\r", null, "pwd", sent::add) { error("Cleared a hidden draft") }
        sendTerminalKey("\t", "pwd", "pwd", sent::add) { error("Tab cleared the draft") }
        assertEquals(listOf("\r", "\t"), sent)
    }
}
