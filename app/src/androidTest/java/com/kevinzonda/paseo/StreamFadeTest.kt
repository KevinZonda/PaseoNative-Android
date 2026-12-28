package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.feature.chat.LocalBeforeTurnReflow
import com.kevinzonda.paseo.feature.chat.rememberStreamFade
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.RichMarkdown
import com.kevinzonda.paseo.feature.media.TranscriptMarkdownCache
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamFadeTest {
    @get:Rule val compose = createComposeRule()
    private var text by mutableStateOf("甲")
    private var duration by mutableIntStateOf(240)
    private var layouts = 0

    @Test fun reopeningHistoryUsesSettledTextWithoutASecondPlaceholder() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val cache = TranscriptMarkdownCache()
        var mounted by mutableStateOf(true)
        var body by mutableStateOf("History paragraph.")
        var reflows = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalTranscriptMarkdown provides cache,
                LocalBeforeTurnReflow provides { reflows += 1 },
            ) {
                if (mounted) RichMarkdown(model, body, 16f, "history", streaming = false)
            }
        }
        fun expectText(count: Int) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(body).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                assertEquals(count, reflows)
                mounted = false
            }
            compose.waitForIdle()
        }
        expectText(1)
        compose.runOnIdle { mounted = true }
        expectText(1)
        compose.runOnIdle { body = "Updated paragraph."; mounted = true }
        expectText(2)
    }

    private fun show(newBlock: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val fade = rememberStreamFade(text, duration, newBlock)
            BasicText(
                AnnotatedString(text),
                Modifier.width(120.dp).background(Color.White).then(fade?.modifier ?: Modifier),
                style = TextStyle(color = Color.Black, fontFamily = FontFamily.Monospace, fontSize = 32.sp),
                onTextLayout = { layouts++; fade?.onLayout?.invoke(it) },
            )
        }
    }

    // Darkest pixel in each glyph. Fully opaque text is black, the background is white.
    private fun frame(): List<Float> {
        val pixels = compose.onNodeWithText(text).captureToImage().toPixelMap()
        val width = with(compose.density) { 32.sp.toPx() }
        return text.indices.map { i ->
            val left = (i * width).toInt()
            val right = ((i + 1) * width).toInt()
            (left until right).minOf { x -> (0 until pixels.height).minOf { y -> pixels[x, y].red } }
        }
    }

    @Test fun overlappingBatchesLeaveEarlierTextStillAndDoNotRemeasure() {
        show()
        val first = frame().single()
        compose.runOnIdle { text += "乙" }
        compose.mainClock.advanceTimeBy(80)
        val second = frame()
        assertEquals(first, second[0])
        assertTrue(second[1] > .1f)
        compose.runOnIdle { text += "丙" }
        compose.mainClock.advanceTimeBy(32)
        val third = frame()
        assertEquals(first, third[0])
        assertTrue("Expected separate fade ages: $third", third[1] < second[1] && third[1] < third[2])
        val count = layouts
        compose.mainClock.advanceTimeBy(300)
        assertTrue(frame().all { it < .05f })
        assertEquals(count, layouts)
    }

    @Test fun newParagraphFadesButReplacementAndDisabledMotionAreImmediate() {
        show(newBlock = true)
        assertTrue(frame().single() > .3f)
        compose.runOnIdle { text = "乙" }
        compose.mainClock.advanceTimeByFrame()
        assertTrue(frame().single() < .05f)
        compose.runOnIdle { duration = 0; text += "丙" }
        compose.mainClock.advanceTimeByFrame()
        assertTrue(frame().all { it < .05f })
    }

    @Test fun durationDefaultsTo240AndPersistsAcrossModelRecreation() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val prefs = Storage(app).prefs
        val saved = prefs.all["streamFadeMs"] as? Int
        var mounted by mutableStateOf(true)
        try {
            prefs.edit().remove("streamFadeMs").apply()
            val model = compose.runOnIdle { PaseoModel(app) }
            compose.setContent { if (mounted) StreamFadeRow(model) }
            compose.onNodeWithText("240 ms").assertIsSelected()
            for (ms in listOf(90, 140, 0, 240)) {
                val label = if (ms == 0) ui("关") else "$ms ms"
                compose.onNodeWithText(label).performClick().assertIsSelected()
                compose.runOnIdle { assertEquals(ms, PaseoModel(app).streamFadeMs) }
            }
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            if (saved == null) prefs.edit().remove("streamFadeMs").apply()
            else prefs.edit().putInt("streamFadeMs", saved).apply()
        }
    }
}
