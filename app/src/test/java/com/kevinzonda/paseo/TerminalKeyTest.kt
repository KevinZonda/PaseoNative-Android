package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.terminal.sendTerminalKey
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
        sendTerminalKey("\t", null, "pwd", sent::add) { error("Tab cleared the draft") }
        sendTerminalKey("\u001b[A", null, "pwd", sent::add) { error("History cleared the draft") }
        assertEquals(listOf("\r", "\t", "\u001b[A"), sent)
    }

    @Test fun historyAndCompletionCannotPrefixTheLocalCommand() {
        val sent = mutableListOf<String>()
        var draft = "pwd"
        for (key in listOf("\t", "\u001b", "\u001b[A", "\r"))
            sendTerminalKey(key, draft, draft, sent::add) { draft = "" }
        assertEquals(listOf("pwd\r"), sent)
        assertEquals("", draft)
        sendTerminalKey("\u0003", "ls", "ls", sent::add) { error("Interrupt cleared the draft") }
        assertEquals(listOf("pwd\r", "\u0003"), sent)
    }
}
