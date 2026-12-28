package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.protocol.HostFileMissing
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.media.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

class MessageImageTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
    }

    @Test fun snapshotChecksActualBytesBeforeReuse() {
        val empty = RichData(byteArrayOf(), "image/png", "a.png")
        val invalid = RichData("not a PNG".toByteArray(), "image/png", "a.png")
        assertThrows(IllegalArgumentException::class.java) { empty.image }
        assertThrows(IllegalArgumentException::class.java) { invalid.image }
        val valid = RichData("<svg/>".toByteArray(), "image/svg+xml", "a.svg")
        assertSame(valid.image, valid.image)
    }

    @Test fun oversizedPublicImageOffersBrowserInsteadOfRetryOrHostDownload() {
        val tile = ImageTile(resolveRichTarget("https://example.org/a.png", "/repo"), "Screenshot")
        val failure = tooLarge(RICH_IMAGE_LIMIT)
        tile.failed(failure, offline = false)
        var opened = 0
        compose.setContent {
            if (mounted.value) RichImageContent(
                tile, true, Modifier.fillMaxSize(), onOversized = { opened++ },
            )
        }
        compose.onNodeWithText(checkNotNull(failure.message), substring = true).assertIsDisplayed()
        compose.onNodeWithText(ui("点按重试"), substring = true).assertDoesNotExist()
        compose.onNodeWithText(ui("下载文件"), substring = true).assertDoesNotExist()
        compose.onNodeWithText(ui("在浏览器中打开"), substring = true).performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(0, tile.revision)
        }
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
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(ui("正在加载图片…")).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(14_800)
        compose.onNodeWithText(ui("正在加载图片…")).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText(ui("暂未找到图片，稍后自动重试"), substring = true).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        row.assertIsDisplayed().assertHeightIsEqualTo(64.dp).performClick()
        compose.runOnIdle {
            assertEquals(1, tile.revision)
            assertNull(tile.error)
            tile.failed(HostFileMissing(), offline = false)
        }
        compose.onNodeWithText(ui("文件不存在或已移动"), substring = true).assertIsDisplayed()
        row.performClick()
        compose.runOnIdle { assertEquals(2, tile.revision) }
    }

    @Test fun longPressShowsOriginalPathWithoutRetrying() {
        val raw = "C:/repo/preview/turns/hello%20world.png"
        val tile = ImageTile(resolveRichTarget(raw, "C:/repo"), "Screenshot")
        tile.waitingForFile(19_000)
        compose.setContent {
            if (mounted.value) TranscriptSelection {
                Column {
                    Text("See the screenshot")
                    RichImageContent(tile, false, Modifier.fillMaxWidth().height(64.dp))
                }
            }
        }
        compose.onNodeWithText(ui("暂未找到图片，稍后自动重试"), substring = true).assertIsDisplayed()
        compose.onNodeWithText(ui("暂未找到图片，稍后自动重试"), substring = true, useUnmergedTree = true)
            .performTouchInput { longClick() }
        compose.onNodeWithText(raw).assertIsDisplayed()
        compose.onNodeWithText(ui("复制路径")).assertIsDisplayed()
        compose.onNodeWithText(ui("重新加载")).assertIsDisplayed()
        compose.onNodeWithText(ui("保存到相册")).assertDoesNotExist()
        compose.onNodeWithText(ui("原图另存为")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, tile.revision) }
    }
}
