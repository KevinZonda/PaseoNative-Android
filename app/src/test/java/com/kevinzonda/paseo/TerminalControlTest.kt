package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.terminal.TerminalControl
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalControlTest {
    @Test fun tapAppliesToOneKeyAndTapAgainCancels() {
        val next = TerminalControl.Off.tap()
        assertEquals(TerminalControl.Next, next)
        assertEquals("\u0003", next.encode("c"))
        assertEquals("c", next.afterKey().encode("c"))
        assertEquals(TerminalControl.Off, next.tap())
    }

    @Test fun lockedControlSurvivesKeysUntilTapped() {
        val locked = TerminalControl.Locked
        assertEquals("\u0004", locked.encode("D"))
        assertEquals("\u001a", locked.afterKey().encode("z"))
        assertEquals("\u001b", locked.encode("["))
        assertEquals("\u0000", locked.encode(" "))
        assertEquals("\u007f", locked.encode("?"))
        assertEquals(TerminalControl.Off, locked.tap())
    }

    @Test fun controlPreservesSequencesCommandsAndUnicode() {
        for (text in listOf("\u001b[D", "\u0003", "\r", "\t", "ls -a\r", "文", "é", "🙂")) {
            assertEquals(text, TerminalControl.Locked.encode(text))
        }
    }
}
