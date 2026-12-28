package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.feature.chat.ChatTranscript
import com.kevinzonda.paseo.feature.chat.ChatViewport
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GlassBackdropTest {
    @get:Rule val compose = createComposeRule()

    @Test fun transcriptOnlyRecordsWhenGlassCanSampleIt() {
        val records = AtomicInteger()
        var level by mutableIntStateOf(0)
        var inspection by mutableStateOf(false)
        var tint by mutableStateOf(Color.Red)
        compose.setContent {
            val backdrop = rememberCouiBackdrop {
                records.incrementAndGet()
                drawContent()
            }
            CompositionLocalProvider(LocalGlassLevel provides level, LocalInspectionMode provides inspection) {
                Box(Modifier.size(240.dp)) {
                    ChatTranscript(backdrop, ChatViewport(240.dp, 0.dp, 60.dp, false), 40.dp, false) {
                        Box(Modifier.fillMaxSize().background(tint).testTag("messages"))
                    }
                }
            }
        }

        fun checkMessages(expected: Color) {
            val pixels = compose.onNodeWithTag("messages").captureToImage().toPixelMap()
            assertEquals(expected, pixels[pixels.width / 2, pixels.height / 2])
        }

        checkMessages(Color.Red)
        assertEquals(0, records.get())
        compose.runOnIdle { level = 1 }
        checkMessages(Color.Red)
        assertTrue(records.get() > 0)

        compose.runOnIdle { level = 0 }
        val stopped = compose.runOnIdle { records.get() }
        compose.runOnIdle { tint = Color.Blue }
        checkMessages(Color.Blue)
        assertEquals(stopped, records.get())

        compose.runOnIdle {
            level = 2
            inspection = true
        }
        checkMessages(Color.Blue)
        assertEquals(stopped, records.get())
        compose.runOnIdle { inspection = false }
        checkMessages(Color.Blue)
        assertTrue(records.get() > stopped)
    }
}
