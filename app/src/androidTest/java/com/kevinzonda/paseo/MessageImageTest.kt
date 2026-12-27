package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

class MessageImageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun snapshotChecksActualBytesBeforeReuse() {
        val empty = RichData(byteArrayOf(), "image/png", "a.png")
        val invalid = RichData("not a PNG".toByteArray(), "image/png", "a.png")
        assertThrows(IllegalArgumentException::class.java) { empty.image }
        assertThrows(IllegalArgumentException::class.java) { invalid.image }
        val valid = RichData("<svg/>".toByteArray(), "image/svg+xml", "a.svg")
        assertSame(valid.image, valid.image)
    }

    @Test fun missingPreviewKeepsItsLabelAndRetryTargetWhileWaiting() {
        val tile = ImageTile(resolveRichTarget("preview.png", "/repo"), "Screenshot")
        tile.waitingForFile()
        compose.setContent {
            Box(Modifier.width(300.dp).height(64.dp)) {
                RichImageContent(tile, full = false, modifier = Modifier.fillMaxSize())
            }
        }
        val row = compose.onNodeWithText("Screenshot")
        row.assertIsDisplayed().assertHeightIsEqualTo(64.dp).performClick()
        compose.runOnIdle {
            assertEquals(1, tile.revision)
            assertNull(tile.error)
            tile.failed(HostFileMissing(), offline = false)
        }
        compose.onNodeWithText(ui("主机上暂未找到图片文件"), substring = true).assertIsDisplayed()
        row.performClick()
        compose.runOnIdle { assertEquals(2, tile.revision) }
    }
}
