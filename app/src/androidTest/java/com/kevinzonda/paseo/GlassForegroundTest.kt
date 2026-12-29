package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.composerGlass
import com.kevinzonda.paseo.design.chatGlass
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GlassForegroundTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editorRedrawsWithoutRecordingThePanelAgain() {
        var isolated by mutableStateOf(false)
        var indicator by mutableStateOf(Color.Red)
        var background by mutableStateOf(Color.Yellow)
        var records = 0
        compose.setContent {
            val backdrop = rememberCouiBackdrop()
            Box(Modifier.size(240.dp, 120.dp).testTag("scene"), contentAlignment = Alignment.Center) {
                Spacer(Modifier.matchParentSize().couiBackdrop(backdrop).drawBehind { drawRect(background) })
                val panel = Modifier.size(180.dp, 64.dp).drawWithContent {
                    records++
                    drawContent()
                }
                val surface = if (isolated) panel.composerGlass(backdrop, 28.dp, 1)
                    else panel.chatGlass(backdrop, 28.dp, 1)
                Box(surface, contentAlignment = Alignment.Center) {
                    Spacer(Modifier.size(16.dp).drawBehind { drawCircle(indicator) })
                }
            }
        }
        fun pixels() = compose.onNodeWithTag("scene").captureToImage().asAndroidBitmap()
        val red = pixels()
        val before = compose.runOnIdle { records }
        compose.runOnIdle { indicator = Color.Blue }
        compose.runOnIdle { assertTrue(records > before) }
        val blue = pixels()
        assertFalse(blue.sameAs(red))

        compose.runOnIdle { isolated = true }
        assertTrue(blue.sameAs(pixels()))
        val after = compose.runOnIdle { records }
        compose.runOnIdle { indicator = Color.Red }
        compose.runOnIdle { assertEquals(after, records) }
        assertTrue(red.sameAs(pixels()))

        compose.runOnIdle { background = Color.Cyan }
        val changed = pixels()
        assertFalse(changed.sameAs(red))
        compose.runOnIdle { isolated = false }
        assertTrue(changed.sameAs(pixels()))
    }
}
