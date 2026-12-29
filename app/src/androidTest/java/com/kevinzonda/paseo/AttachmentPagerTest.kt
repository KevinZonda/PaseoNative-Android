package com.kevinzonda.paseo

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.composer.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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

    @Test fun spinnerOnlyAppearsForASlowPageWithoutAPreview() {
        val spinner = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        var thumbnail by mutableStateOf(false)
        var full by mutableStateOf<Result<ImageBitmap>?>(null)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (mounted) LocalImagePreview(full, "photo", Modifier, {}) { ready ->
                if (thumbnail) SideEffect(ready)
            }
        }
        compose.mainClock.advanceTimeBy(150)
        compose.onNode(spinner).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(500)
        compose.onNode(spinner).assertExists()
        thumbnail = true
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(spinner).assertDoesNotExist()
        full = Result.success(ImageBitmap(32, 32))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("photo").assertExists()
        compose.onNode(spinner).assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }

    @Test fun traySharesConcurrentThumbnailReadsAndDropsRemovedFiles() {
        fun photo() = PendingFile.Photo("same.jpg", "image/jpeg", "data")
        val first = photo()
        val second = photo()
        var files by mutableStateOf(listOf(first, second))
        val reads = CopyOnWriteArrayList<PendingFile>()
        var completed by mutableIntStateOf(0)
        compose.setContent {
            if (!mounted) return@setContent
            val slots = rememberPendingThumbnails(files)
            val file = files.first()
            LaunchedEffect(file) {
                // Summary and expanded row request the same thumbnail on first composition.
                coroutineScope {
                    repeat(2) {
                        launch {
                            slots.getValue(file).load {
                                reads += file
                                ImageBitmap(32, 32)
                            }
                        }
                    }
                }
                checkNotNull(slots.getValue(file).image)
                completed++
            }
        }
        compose.waitUntil(5_000) { completed == 1 }
        assertEquals(listOf(first), reads.toList())
        files = listOf(second, first)
        compose.waitUntil(5_000) { completed == 2 }
        files = listOf(first)
        compose.waitUntil(5_000) { completed == 3 }
        assertEquals(listOf(first, second), reads.toList())
        files = listOf(second)
        compose.waitUntil(5_000) { completed == 4 }
        assertEquals(listOf(first, second, second), reads.toList())
    }

    @Test fun adjacentImageIsDecodedOnceAndReusedOnReturn() {
        val reads = CopyOnWriteArrayList<Int>()
        val pages = listOf(0, 1, 2)
        compose.setContent {
            if (!mounted) return@setContent
            val pager = rememberPagerState { pages.size }
            val previews = rememberLocalPreviews(pages, pager, { it != 2 }) {
                reads += it
                ImageBitmap(32, 32)
            }
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                Box(Modifier.fillMaxSize()) {
                    LocalImagePreview(previews[page], "page $page", Modifier, {}) {}
                }
            }
        }
        fun awaitPage(page: Int) {
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription("page $page").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("page $page").assertIsDisplayed()
        }
        awaitPage(0)
        compose.waitUntil(5_000) { reads.size >= 2 }
        compose.onRoot().performTouchInput { swipeLeft() }
        awaitPage(1)
        compose.onRoot().performTouchInput { swipeRight() }
        awaitPage(0)
        assertEquals(listOf(0, 1), reads.toList())
    }

    @Test fun videoPageHasTheSameDoneActionAsImages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val loader = localGalleryLoader(context)
        val video = GalleryItem(context.photoUri(uuid()).toString(), "clip.mp4", "video/mp4", 0)
        val completions = mutableListOf<String>()
        try {
            // A missing codec or a player error must not hide attachment controls.
            compose.setContent {
                if (mounted) AttachmentPreview(
                    listOf(video), video.uri, loader, listOf("first"), null,
                    back = {}, onPage = {}, toggle = {}, complete = { completions += it },
                )
            }
            compose.onNodeWithText(ui("完成 ({0})", 2)).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(listOf(video.uri), completions) }
        } finally {
            loader.shutdown()
        }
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
            val completions = mutableListOf<String>()
            compose.setContent {
                if (!mounted) return@setContent
                AttachmentPreview(
                    pages, anchor, loader, selected, null,
                    back = { error("Horizontal swipes should not dismiss the preview") },
                    onPage = { anchor = it },
                    toggle = { selected = if (it in selected) selected - it else selected + it },
                    complete = { completions += it },
                )
            }
            fun done(count: Int) = compose.onNodeWithText(ui("完成 ({0})", count))
                .assertIsDisplayed().assertIsEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertHeightIsAtLeast(48.dp)
            fun selection(counter: String, file: String, order: Int = 0): SemanticsNodeInteraction {
                val label = if (order == 0) ui("选择 {0}", file)
                    else ui("第 {0} 项，取消选择 {1}", order, file)
                val checkbox = hasContentDescription(label) and isEnabled()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText(counter).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodes(checkbox).fetchSemanticsNodes().isNotEmpty()
                }
                val node = compose.onNode(checkbox)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
                    .assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
                if (order == 0) node.assertIsOff()
                else node.assertIsOn().assertTextEquals("$order")
                return node
            }
            val bounds = selection("2 / 3", "1.jpg").fetchSemanticsNode().boundsInRoot
            done(1).performClick()
            compose.onRoot().performTouchInput { swipeLeft() }
            selection("3 / 3", "2.jpg").performClick()
            done(1).performClick()
            compose.runOnIdle {
                assertEquals(listOf(media[2].uri), selected)
                pages = media.reversed()
            }
            assertEquals(bounds, selection("1 / 3", "2.jpg", 1).fetchSemanticsNode().boundsInRoot)
            compose.onRoot().performTouchInput { swipeLeft() }
            val second = selection("2 / 3", "1.jpg")
            done(2).performClick()
            second.performClick()
            selection("2 / 3", "1.jpg", 2)
            done(2).performClick()
            compose.onRoot().performTouchInput { swipeRight() }
            selection("1 / 3", "2.jpg", 1).performClick()
            compose.onRoot().performTouchInput { swipeLeft() }
            selection("2 / 3", "1.jpg", 1).performClick()
            compose.onRoot().performTouchInput { swipeRight() }
            selection("1 / 3", "2.jpg")
            compose.runOnIdle {
                assertEquals(emptyList<String>(), selected)
                assertEquals(media[2].uri, anchor)
                assertEquals(listOf(1, 2, 1, 1).map { media[it].uri }, completions)
            }
        } finally {
            loader.shutdown()
            ids.forEach { context.photoFile(it).delete() }
        }
    }
}
