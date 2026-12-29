package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTranscriptTest {
    private val entry = Entry("tail", json("type" to "assistant_message"), "turn", 1L)
    private val row = StreamRow(listOf(entry))

    @Test fun loadingAndApprovalsTakePrecedenceOverBusy() {
        val empty = ChatTranscript(emptyList(), tailRunning = false)
        assertEquals(TranscriptActivity.Loading, empty.activity(loading = true, busy = true, approvalsEmpty = true))
        assertEquals(TranscriptActivity.None, empty.activity(loading = true, busy = true, approvalsEmpty = false))
        assertEquals(TranscriptActivity.Running, empty.activity(loading = false, busy = true, approvalsEmpty = true))
    }

    @Test fun imageAndCompactionDoNotInsertAnExtraRunningRow() {
        val image = row.copy(localKey = "pending")
        fun activity(vararg rows: StreamRow) = ChatTranscript(rows.toList(), tailRunning = true)
            .activity(loading = false, busy = true, approvalsEmpty = true)
        assertEquals(TranscriptActivity.LocalMessage, activity(image, row))
        assertEquals(TranscriptActivity.Running, activity(row, image))
        assertEquals(TranscriptActivity.None, activity(image, row.copy(pendingCompaction = true)))
    }

    @Test fun aSettledReplyReplacesTheSpinnerBeforeTheHostBecomesIdle() {
        val footer = StreamFooter(entry, "", "", true, null, false, emptyList())
        val rows = listOf(row.copy(footer = footer))
        fun activity(running: Boolean) = ChatTranscript(rows, running)
            .activity(loading = false, busy = true, approvalsEmpty = true)
        assertEquals(TranscriptActivity.Running, activity(true))
        assertEquals(TranscriptActivity.None, activity(false))
    }
}
