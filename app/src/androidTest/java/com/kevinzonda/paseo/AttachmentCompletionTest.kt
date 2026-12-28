package com.kevinzonda.paseo

import android.Manifest.permission.READ_MEDIA_IMAGES
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.feature.media.ZoomableImage
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AttachmentCompletionTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val inserted = mutableListOf<Uri>()
    private var mounted by mutableStateOf(true)
    private var remaining by mutableIntStateOf(FILE_LIMIT)
    private val batches = mutableListOf<List<PendingFile>>()

    @After fun cleanUp() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        inserted.forEach { resolver.delete(it, null, null) }
    }

    private fun show(count: Int): List<String> {
        assumeTrue(context.hasAttachmentPermission(READ_MEDIA_IMAGES))
        val names = List(count) { "preview-${uuid()}.png" }
        for (name in names) {
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            inserted += uri
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            checkNotNull(resolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
        compose.setContent {
            if (mounted) AttachmentPicker(remaining, 0, { mounted = false }, emptyList()) { uris, captures, edits ->
                batches += context.stageAttachments(emptyList(), uris, captures, edits)
            }
        }
        return names
    }

    private fun press(matcher: SemanticsMatcher) {
        val ready = matcher and isEnabled() and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(ready).performClick()
    }

    private fun finish(count: Int): List<PendingFile> {
        press(hasText(ui("完成 ({0})", count)))
        compose.waitUntil(15_000) {
            compose.waitForIdle()
            !mounted
        }
        return batches.single()
    }

    @Test fun narrowPreviewKeepsDoneBelowTheZoomControls() {
        compose.setContent {
            if (mounted) Box(Modifier.size(300.dp, 240.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                ZoomableImage(
                    toggle = {},
                    actions = { Box(Modifier.size(44.dp).testTag("edit")) },
                    trailing = { Box(Modifier.size(96.dp, 48.dp).testTag("done")) },
                ) { modifier, ratio ->
                    SideEffect { ratio(1f) }
                    Box(modifier)
                }
            }
        }
        val edit = compose.onNodeWithTag("edit").assertIsDisplayed().getUnclippedBoundsInRoot()
        val done = compose.onNodeWithTag("done").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(edit.bottom < done.top)
        assertTrue(done.right > edit.right)
    }

    @Test fun doneAddsAnUncheckedPhoto() {
        val name = show(1).single()
        press(hasContentDescription(name))
        assertEquals(name, finish(1).single().name)
    }

    @Test fun doneRespectsDeselectInPreview() {
        val (first, second) = show(2)
        press(hasContentDescription(ui("选择 {0}", first)))
        press(hasContentDescription(second))
        press(hasContentDescription(ui("选择 {0}", second)))
        press(hasContentDescription(ui("第 {0} 项，取消选择 {1}", 2, second)))
        compose.onNodeWithContentDescription(ui("选择 {0}", second)).assertIsOff()
        assertEquals(listOf(first), finish(1).map { it.name })
    }

    @Test fun doneNeverCommitsAPartialSelectionAndAppendsInOrder() {
        remaining = 1
        val (first, second) = show(2)
        press(hasContentDescription(ui("选择 {0}", first)))
        press(hasContentDescription(second))
        press(hasText(ui("完成 ({0})", 2)))
        compose.onNodeWithText(ui("最多可添加 {0} 个附件，还可选 {1} 个", FILE_LIMIT, 0)).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(batches.isEmpty())
            remaining = 2
        }
        compose.waitForIdle()
        assertEquals(listOf(first, second), finish(2).map { it.name })
    }

    @Test fun doneUsesTheSelectedEditOnce() {
        val name = show(1).single()
        press(hasContentDescription(name))
        press(hasContentDescription(ui("编辑图片")))
        press(hasContentDescription(ui("裁切")))
        press(hasText("1:1"))
        press(hasText(ui("完成")))
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(ui("第 {0} 项，取消选择 {1}", 1, name))
                .fetchSemanticsNodes().isNotEmpty()
        }
        press(hasContentDescription(ui("第 {0} 项，取消选择 {1}", 1, name)))
        compose.onNodeWithText(ui("完成 ({0})", 0)).assertIsNotEnabled()
        press(hasContentDescription(ui("选择 {0}", name)))
        compose.runOnIdle { assertTrue(batches.isEmpty()) }
        val history = checkNotNull((finish(1).single() as PendingFile.Photo).edit)
        assertNotEquals(history.frames.first().crop, history.frames.last().crop)
    }
}
