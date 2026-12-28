package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.feature.tools.DiagnosticCrashHandler
import com.kevinzonda.paseo.feature.tools.DiagnosticJournal
import com.kevinzonda.paseo.feature.tools.LogRow
import com.kevinzonda.paseo.feature.tools.LogStep
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticJournalTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun event(index: Int) = LogRow(index.toLong(), 42, "0.30.0", LogStep.Queue, "queue=$index")

    @Test fun survivesRestartAndLimitsHistory() {
        val journal = DiagnosticJournal(tmp.root)
        repeat(350) { journal.append(event(it)) }
        repeat(8) { journal.crash(1000L + it, 42, "0.30.0", true, Error(), listOf(event(it))) }
        val opened = DiagnosticJournal(tmp.root)
        assertEquals((349 downTo 50).map(::event), opened.rows())
        assertEquals((1007L downTo 1002L).toList(), opened.crashes().map { it.time })
        opened.clear()
        assertTrue(opened.rows().isEmpty())
        assertTrue(opened.crashes().isEmpty())
    }

    @Test fun rotatesAndSkipsTruncatedRecords() {
        val journal = DiagnosticJournal(tmp.root, segmentSize = 1)
        repeat(4) { journal.append(event(it)) }
        tmp.root.resolve("events").appendText("malformed")
        assertEquals(listOf(event(3), event(2)), journal.rows())
    }

    @Test fun neverIncludesMessagesOrSourcePathsAndKeepsCause() {
        val error = IllegalStateException("secret message", IOException("wss://secret.example"))
        error.stackTrace = arrayOf(StackTraceElement("example.App", "send", "/secret/path.kt", 27))
        error.addSuppressed(IllegalArgumentException("secret"))
        val journal = DiagnosticJournal(tmp.root)
        journal.crash(1000, 42, "0.30.0", false, error, (1..40).map(::event))
        val crash = journal.crashes().single()
        assertEquals("java.lang.IllegalStateException", crash.summary)
        assertFalse(crash.stack.contains("secret"))
        assertTrue(crash.stack.contains("example.App.send(unknown:27)"))
        assertTrue(crash.stack.contains("Caused by: java.io.IOException"))
        assertTrue(crash.stack.contains("queue=40"))
        assertFalse(crash.stack.contains("queue=8\n"))
    }

    @Test fun delegatesToAndroidEvenIfCaptureFails() {
        val failing = Thread.currentThread()
        val cause = IllegalStateException()
        var delegated = 0
        val handler = DiagnosticCrashHandler({ thread, error ->
            assertSame(failing, thread)
            assertSame(cause, error)
            delegated++
        }) { _, _ -> throw IOException("full") }
        handler.uncaughtException(failing, cause)
        assertEquals(1, delegated)
    }
}
