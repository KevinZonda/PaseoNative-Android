package com.kevinzonda.paseo

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AttachmentPagerTest {
    @get:Rule val compose = createComposeRule()

    // Dispose COUI press springs on Main before the test scheduler shuts down.
    private var mounted by mutableStateOf(true)

    @org.junit.After fun dismissPreview() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test
    fun swipesAndReordersKeepSelectionOnTheDisplayedImage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ids = List(3) { uuid() }
        val loader = localGalleryLoader(context)
        try {
            val media = ids.mapIndexed { index, id ->
                val file = context.photoFile(id)
                file.parentFile?.mkdirs()
                val bitmap = Bitmap.createBitmap(160, 480, Bitmap.Config.ARGB_8888)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bitmap.recycle()
                GalleryItem(context.photoUri(id).toString(), "$index.jpg", "image/jpeg", file.length())
            }
            var pages by mutableStateOf(media)
            var anchor by mutableStateOf(media[1].uri)
            var selected by mutableStateOf(emptyList<String>())
            compose.setContent {
                if (!mounted) return@setContent
                AttachmentPreview(
                    pages, anchor, loader, selected, null,
                    back = { error("Horizontal swipes should not dismiss the preview") },
                    onPage = { anchor = it },
                    toggle = { selected = if (it in selected) selected - it else selected + it },
                )
            }
            fun waitForPage(counter: String, action: String) {
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText(counter).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty()
                }
            }
            waitForPage("2 / 3", ui("选择"))
            compose.onRoot().performTouchInput { swipeLeft() }
            waitForPage("3 / 3", ui("选择"))
            compose.onNodeWithText(ui("选择")).performClick()
            compose.runOnIdle {
                assertEquals(listOf(media[2].uri), selected)
                pages = media.reversed()
            }
            waitForPage("1 / 3", ui("取消选择"))
            compose.onNodeWithText(ui("取消选择")).performClick()
            compose.onRoot().performTouchInput { swipeLeft() }
            waitForPage("2 / 3", ui("选择"))
            compose.onRoot().performTouchInput { swipeRight() }
            waitForPage("1 / 3", ui("选择"))
            compose.runOnIdle {
                assertEquals(emptyList<String>(), selected)
                assertEquals(media[2].uri, anchor)
            }
        } finally {
            loader.shutdown()
            ids.forEach { context.photoFile(it).delete() }
        }
    }
}
