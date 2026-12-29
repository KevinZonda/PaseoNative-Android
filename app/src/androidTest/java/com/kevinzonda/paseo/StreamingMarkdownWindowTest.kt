package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.media.RichMarkdown
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamingMarkdownWindowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longReplyFollowsTheTailAndKeepsTheReadingPositionWhileStreaming() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val reading = StreamReading()
        val list = LazyListState()
        var source by mutableStateOf((1..180).joinToString("\n\n") { "Paragraph $it" })
        var streaming by mutableStateOf(true)
        compose.setContent {
            val pin = rememberTranscriptPin(list) {}
            LazyColumn(Modifier.size(360.dp, 360.dp), state = list, reverseLayout = true) {
                item("reply") {
                    CompositionLocalProvider(LocalStreamReading provides reading) {
                        RichMarkdown(model, source, 16f, "reply", streaming,
                            listState = list, fadeMs = if (streaming) 120 else 0) {
                            if (list.canScrollBackward) pin("reply", false)
                        }
                    }
                }
                item { Spacer(Modifier.height(1.dp)) }
            }
        }
        fun waitFor(count: Int) {
            compose.waitUntil(20_000) { reading.blocks["reply"]?.size == count }
            compose.waitForIdle()
            val visible = compose.onAllNodes(hasText("Paragraph ", substring = true)).fetchSemanticsNodes()
            assertTrue("Expected a bounded window, got ${visible.size}", visible.size in 2..48)
        }
        waitFor(180)
        compose.runOnIdle { source += "\n\nParagraph 181" }
        waitFor(181)
        compose.onNodeWithText("Paragraph 181").assertIsDisplayed()
        compose.runOnIdle {
            val top = reading.blocks.getValue("reply")[90]
            val height = list.layoutInfo.visibleItemsInfo.first().size
            list.requestScrollToItem(0, height - top - list.layoutInfo.viewportSize.height / 2)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Paragraph 91").assertIsDisplayed()
        fun spot() = compose.runOnIdle { checkNotNull(reading.capture(list) { it == "reply" }) }
        val before = spot()
        compose.runOnIdle { source += "\n\nParagraph 182" }
        waitFor(182)
        assertEquals(before.block, spot().block)
        assertEquals(before.top, spot().top)
        compose.runOnIdle { streaming = false }
        compose.waitForIdle()
        compose.onNodeWithText("Paragraph 91").assertIsDisplayed()
    }
}
