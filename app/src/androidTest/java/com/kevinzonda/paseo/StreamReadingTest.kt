package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.ReadingSpot
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.MarkdownHeightKey
import com.kevinzonda.paseo.feature.media.RichMarkdown
import com.kevinzonda.paseo.feature.media.RichMarkdownParser
import com.kevinzonda.paseo.feature.media.TranscriptMarkdownCache
import com.kevinzonda.paseo.feature.media.WindowedMarkdown
import com.kevinzonda.paseo.feature.media.splitLongMarkdownBodies
import com.kevinzonda.paseo.navigation.LocalChatWidth
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamReadingTest {
    @get:Rule val compose = createComposeRule()
    private val list = LazyListState()
    private val positions = mutableListOf<Float>()
    private var source by mutableStateOf("First\n\nSecond\n\nThird")
    private var mounted by mutableStateOf(true)
    private val height get() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "reply" }?.size ?: 0

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun show(loneReply: Boolean = false) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        compose.setContent {
            if (!mounted) return@setContent
            val pin = rememberTranscriptPin(list) {}
            val row = streamRows(listOf(Entry("reply", json("type" to "assistant_message",
                "text" to source), "turn", 1L))).single()
            LazyColumn(
                Modifier.size(310.dp, 460.dp), state = list, reverseLayout = true,
                contentPadding = PaddingValues(top = 18.dp, bottom = 64.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Top),
            ) {
                if (!loneReply) item("running") { Spacer(Modifier.height(40.dp)) }
                item(row.id) { StreamMessage(model, row, running = true, listState = list, pin = pin) }
                if (loneReply) {
                    if (row.needsTopAnchor) item { Spacer(Modifier.height(0.dp)) }
                } else {
                    item("previous") {
                        Spacer(Modifier.height(32.dp).onGloballyPositioned { positions.add(it.positionInRoot().y) })
                    }
                    item { Spacer(Modifier.height(800.dp)) }
                }
            }
        }
        // Wait for the three paragraphs to replace the single-line loading placeholder.
        compose.waitUntil(5000) { height > with(compose.density) { 60.dp.roundToPx() } }
        compose.waitForIdle()
    }

    private fun append(text: String, grows: Boolean = true) {
        val before = compose.runOnIdle { height }
        compose.runOnIdle { source += text }
        compose.waitUntil(5000) { if (grows) height > before else height in 1 until before }
        compose.waitForIdle()
    }

    private fun readAt(index: Int) {
        show()
        compose.runOnIdle { list.requestScrollToItem(index, 12) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(index, list.firstVisibleItemIndex)
            val top = positions.last()
            positions.clear()
            positions.add(top)
        }
        // An unfinished link definition takes a line until its destination arrives.
        append("\n\n[ref]:")
        append(" https://example.org\n\n", grows = false)
        append("Next paragraph")
        compose.runOnIdle {
            assertEquals("Previous message moved: $positions", 1, positions.distinct().size)
        }
    }

    @Test fun searchTemporarilyRevealsOnlyTheMatchingReasoningSpan() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val text = "Before Needle\n  HERE after"
        val entry = Entry("thought", json("type" to "reasoning", "text" to text), "turn", 1L)
        val range = requireNotNull(entry.reasoningMatch("needle here"))
        var hit by mutableStateOf<ReasoningHit?>(null)
        compose.setContent {
            if (!mounted) return@setContent
            LazyColumn(state = list, reverseLayout = true) {
                item(entry.id) { StreamMessage(model, StreamRow(listOf(entry)), reasoningHit = hit, listState = list) }
            }
        }
        compose.onNodeWithText(text).assertDoesNotExist()
        compose.runOnIdle { hit = ReasoningHit(range) }
        val body = compose.onNodeWithText(text).assertIsDisplayed()
        val marked = body.fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val span = marked.spanStyles.single()
        assertEquals("Needle\n  HERE", text.substring(span.start, span.end))
        compose.runOnIdle { hit = null }
        compose.onNodeWithText(text).assertDoesNotExist()
        compose.runOnIdle { hit = ReasoningHit(range) }
        compose.onNodeWithText(ui("思考过程")).performClick()
        compose.onNodeWithText(text).assertDoesNotExist()
    }

    @Test fun shortFirstReplyKeepsItsHeightWhenMarkdownResolves() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val samples = listOf("你好", "[Hi](https://example.org)")
        val heights = samples.map { mutableListOf<Int>() }
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Column(Modifier.width(280.dp)) {
                    samples.forEachIndexed { i, sample ->
                        Box(Modifier.onSizeChanged { heights[i].add(it.height) }) {
                            RichMarkdown(model, sample, 16f, "reply-$i", streaming = true)
                        }
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Hi").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("你好").assertIsDisplayed()
        compose.runOnIdle {
            heights.forEach { assertEquals("First reply resized: $it", 1, it.distinct().size) }
        }
    }

    @Test fun slightScrollWithRunningIndicatorVisible() = readAt(0)

    @Test fun readingInsideTheReply() = readAt(1)

    @Test fun placeholderReusesOnlyTheMatchingPaneAndProseWidths() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val text = "A paragraph that wraps. ".repeat(15) + "\n\n```kt\nval ready = true\n```"
        val cache = TranscriptMarkdownCache()
        val heights = mutableListOf<Int>()
        val key = with(compose.density) {
            MarkdownHeightKey(text, 310.dp.roundToPx(), density, fontScale, 16f, 200.dp.roundToPx())
        }
        cache.storeHeight(key, 480)
        cache.storeHeight(key.copy(width = key.proseWidth), 360)
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalChatWidth provides 200.dp, LocalTranscriptMarkdown provides cache) {
                LazyColumn(Modifier.size(310.dp, 390.dp), state = list, reverseLayout = true) {
                    item("reply") {
                        RichMarkdown(model, text, 16f, "reply", streaming = false,
                            modifier = Modifier.onSizeChanged { heights.add(it.height) }, listState = list)
                    }
                }
            }
        }
        compose.waitUntil(15_000) { heights.size >= 2 }
        compose.runOnIdle {
            assertEquals(480, heights.first())
            assertEquals(height, cache.height(key))
            assertEquals(360, cache.height(key.copy(width = key.proseWidth)))
        }
    }

    @Test fun aDeepParagraphSurvivesReopeningAtADifferentWidthAndHeight() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val text = (1..40).joinToString("\n\n") { "## Paragraph $it\n\nA sentence that wraps on a narrow display." }
        val reading = StreamReading()
        var reopen by mutableStateOf<ReadingSpot?>(null)
        val reopened = LazyListState()
        var restored by mutableStateOf(false)
        compose.setContent {
            if (!mounted) return@setContent
            val target = reopen
            key(target) {
                val state = if (target == null) list else reopened
                LazyColumn(
                    if (target == null) Modifier.size(320.dp, 260.dp) else Modifier.size(225.dp, 390.dp),
                    state = state, reverseLayout = true,
                    contentPadding = PaddingValues(top = 24.dp, bottom = 60.dp),
                ) {
                    item("reply") {
                        CompositionLocalProvider(LocalStreamReading provides reading) {
                            RichMarkdown(model, text, 16f, "reply", streaming = false, listState = state)
                        }
                    }
                }
                if (target != null) LaunchedEffect(state) {
                    reading.restore(state, 0, target, markdown = true)
                    val after = checkNotNull(reading.capture(state) { true })
                    assertEquals(target.block, after.block)
                    assertEquals(target.top, after.top)
                    restored = true
                }
            }
        }
        compose.waitUntil(45_000) { reading.blocks.containsKey("reply") }
        compose.runOnIdle { list.requestScrollToItem(0, height / 2) }
        compose.waitForIdle()
        compose.runOnIdle {
            val before = checkNotNull(reading.capture(list) { true })
            assertTrue(before.block > 10)
            reopen = before
        }
        compose.waitUntil(45_000) { restored }
        compose.runOnIdle {
            val settled = checkNotNull(reading.capture(reopened) { true })
            assertEquals(reopen?.block, settled.block)
            assertEquals(reopen?.top, settled.top)
        }
    }

    @Test fun longHistoryComposesOnlyNearbyParagraphsInBothDirections() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val text = (1..240).joinToString("\n\n") { "Paragraph $it" }
        val reading = StreamReading()
        compose.setContent {
            if (!mounted) return@setContent
            LazyColumn(Modifier.size(310.dp, 390.dp), state = list, reverseLayout = true) {
                item("reply") {
                    CompositionLocalProvider(LocalStreamReading provides reading) {
                        RichMarkdown(model, text, 16f, "reply", streaming = false, listState = list)
                    }
                }
            }
        }
        compose.waitUntil(15_000) { reading.blocks.containsKey("reply") }
        fun visible(number: Int) {
            compose.onNodeWithText("Paragraph $number").assertIsDisplayed()
            val mounted = compose.onAllNodes(hasText("Paragraph ", substring = true)).fetchSemanticsNodes()
            assertTrue("Too many off-screen paragraphs: ${mounted.size}", mounted.size in 2..45)
        }
        visible(240)
        fun seek(paragraph: Int) {
            compose.runOnIdle {
                val top = reading.blocks.getValue("reply")[paragraph - 1]
                val row = list.layoutInfo.visibleItemsInfo.single()
                list.requestScrollToItem(0, (row.size - top - list.layoutInfo.viewportSize.height / 2).coerceAtLeast(0))
            }
            compose.waitForIdle()
            visible(paragraph)
        }
        seek(128)
        seek(1)
        seek(194)
        seek(240)
    }

    @Test fun longPressDragSelectsAcrossWindowedParagraphs() {
        val text = (1..120).joinToString("\n\n") { "Paragraph $it" }
        val chunks = splitLongMarkdownBodies(RichMarkdownParser().update(text, false).blocks)
        val selection = SelectionState()
        compose.setContent {
            if (!mounted) return@setContent
            LazyColumn(Modifier.size(310.dp, 400.dp), state = list, reverseLayout = true) {
                item("reply") {
                    TranscriptSelection(state = selection) {
                        WindowedMarkdown(Modifier.fillMaxWidth(), list, "reply", text, 16f, chunks, null, selection) {
                            BasicText("Paragraph ${it + 1}")
                        }
                    }
                }
            }
        }
        val start = compose.onNodeWithText("Paragraph 116")
        val from = start.fetchSemanticsNode().boundsInRoot
        val to = compose.onNodeWithText("Paragraph 119").fetchSemanticsNode().boundsInRoot
        start.performTouchInput {
            down(Offset(5f, centerY))
            advanceEventTime(700)
            moveTo(Offset(centerX, centerY + to.top - from.top), delayMillis = 100)
            up()
        }
        compose.runOnIdle {
            assertTrue(selection.selectedTexts.size >= 3)
            selection.clear()
        }
    }

    @Test fun readingALongReplyWithNoOlderMessages() {
        show(loneReply = true)
        append("\n\nLong paragraph".repeat(32))
        compose.runOnIdle { list.requestScrollToItem(0, 100) }
        compose.waitForIdle()
        fun top() = compose.runOnIdle { height - list.firstVisibleItemScrollOffset }
        val initial = top()
        append("\n\n[ref]:")
        assertEquals(initial, top())
        append(" https://example.org\n\n", grows = false)
        assertEquals(initial, top())
    }

    @Test fun bottomFollowsNewLines() {
        show()
        compose.runOnIdle { list.requestScrollToItem(1, 12) }
        compose.waitForIdle()
        append("\n\nWhile reading")
        compose.runOnIdle { list.requestScrollToItem(0) }
        compose.waitForIdle()
        val top = compose.runOnIdle { positions.last() }
        append("\n\nNext paragraph")
        compose.runOnIdle {
            assertFalse(list.canScrollBackward)
            assertTrue(positions.last() < top)
        }
    }
}
