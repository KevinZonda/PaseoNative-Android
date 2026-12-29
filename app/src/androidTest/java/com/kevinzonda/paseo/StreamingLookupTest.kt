package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.StreamRow
import com.kevinzonda.paseo.feature.chat.StreamingRows
import com.kevinzonda.paseo.feature.chat.rememberInspectedRow
import com.kevinzonda.paseo.feature.subagent.rememberSubagentLaunches
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamingLookupTest {
    @get:Rule val compose = createComposeRule()

    private class Tracked<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size get() = items.size
        override fun get(index: Int): T = items[index].also { reads++ }
    }

    private val launch = Entry(
        "launch", json("type" to "tool_call", "detail" to json("type" to "sub_agent")), "t", 1,
    )
    private val text = Entry("reply", json("type" to "assistant_message"), "t", 2)

    @Test fun changingTailReusesHistoryAndReplacingTheTranscriptInvalidatesBothLookups() {
        val prefix = Tracked(listOf(launch) + List(1000) { text.copy(id = "row$it") })
        val history = Tracked(prefix.reversed().map { StreamRow(listOf(it)) })
        var tail by mutableStateOf(text)
        var reset by mutableStateOf(false)
        var selected by mutableStateOf(launch.id)
        var launches = emptyList<Entry>()
        var inspected: StreamRow? = null
        compose.setContent {
            val entries = if (reset) listOf(text) else TailSnapshot(prefix, listOf(tail))
            val rows = if (reset) emptyList() else StreamingRows(StreamRow(listOf(tail)), history)
            launches = rememberSubagentLaunches(entries)
            inspected = rememberInspectedRow(rows, selected)
        }
        compose.runOnIdle {
            assertEquals(listOf(launch), launches)
            assertSame(launch, inspected?.entries?.single())
            prefix.reads = 0
            history.reads = 0
            tail = text.copy(text = "streaming")
        }
        val second = launch.copy(id = "second")
        compose.runOnIdle {
            assertEquals(0, prefix.reads)
            assertEquals(0, history.reads)
            tail = second
            selected = second.id
        }
        compose.runOnIdle {
            assertEquals(listOf(launch, second), launches)
            assertSame(second, inspected?.entries?.single())
            tail = text
        }
        compose.runOnIdle {
            assertEquals(listOf(launch), launches)
            assertNull(inspected)
            selected = launch.id
        }
        compose.runOnIdle {
            assertSame(launch, inspected?.entries?.single())
            reset = true
        }
        compose.runOnIdle {
            assertTrue(launches.isEmpty())
            assertNull(inspected)
        }
    }
}
