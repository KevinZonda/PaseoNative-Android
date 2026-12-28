package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.design.tactile
import com.kevinzonda.paseo.feature.composer.AttachmentGrid
import com.kevinzonda.paseo.feature.composer.GalleryAccess
import com.kevinzonda.paseo.feature.composer.GalleryItem
import com.kevinzonda.paseo.feature.composer.localGalleryLoader
import com.kevinzonda.paseo.feature.media.MediaPreviewHeader
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AttachmentLayoutTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun shortGalleryKeepsMoreAboveTheVideoHintAndTwoLineNotices() {
        val items = List(10) { GalleryItem("test://$it", "$it.mp4", "video/mp4", 10L) }
        lateinit var list: LazyListState
        var notice by mutableStateOf<String?>(null)
        var clicks = 0
        compose.setContent {
            if (!mounted) return@setContent
            val context = LocalContext.current
            val loader = remember { localGalleryLoader(context) }
            DisposableEffect(loader) { onDispose { loader.shutdown() } }
            val host = LocalWindowInfo.current
            val size = with(LocalDensity.current) { IntSize(780.dp.roundToPx(), 360.dp.roundToPx()) }
            val window = remember(host, size) {
                object : WindowInfo by host { override val containerSize = size }
            }
            CompositionLocalProvider(LocalMotion provides false, LocalWindowInfo provides window) {
                // Simulate the 360dp window after 24dp status and 48dp navigation bars.
                Box(Modifier.size(580.dp, 288.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    list = rememberLazyListState()
                    AttachmentGrid(
                        list = list, items = items, access = GalleryAccess.Full,
                        loading = false, failed = false, retry = {}, loader = loader,
                        selected = listOf(items.first().uri), expanded = true,
                        changeSize = {}, modifier = Modifier, backdrop = rememberCouiBackdrop(),
                        close = {}, preview = {}, toggle = {}, authorize = {}, system = { clicks++ },
                        shoot = {}, files = {}, selectedInfo = items.take(1), glass = 0,
                        notice = notice, working = false, confirm = {},
                    )
                }
            }
        }
        fun checkBottom(hint: String) {
            compose.runOnIdle { list.requestScrollToItem(list.layoutInfo.totalItemsCount - 1) }
            val more = compose.onNodeWithText(ui("从系统相册选择更多")).assertIsDisplayed()
            val bounds = more.getUnclippedBoundsInRoot()
            val hintBounds = compose.onNodeWithText(hint).getUnclippedBoundsInRoot()
            assertTrue(bounds.bottom <= hintBounds.top)
            compose.runOnIdle { assertFalse(list.canScrollForward) }
            more.performTouchInput { click() }
        }
        checkBottom(ui("视频将作为文件添加"))
        val longer = "A notice\nwith two lines"
        compose.runOnIdle { notice = longer }
        checkBottom(longer)
        compose.runOnIdle { assertEquals(2, clicks) }
    }

    @Test fun previewTitleAndCounterStayCenteredWhenSelectionChanges() {
        var selected by mutableStateOf(false)
        val name = "long-gallery-filename-for-preview.mp4"
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalMotion provides false) {
                Box(Modifier.width(320.dp).consumeWindowInsets(WindowInsets.safeDrawing).testTag("preview")) {
                    MediaPreviewHeader(name, {}, "2 / 12") {
                        Text(
                            if (selected) ui("取消选择") else ui("选择"),
                            Modifier.width(if (selected) 96.dp else 64.dp)
                                .height(44.dp).tactile { selected = !selected }.testTag("action"),
                        )
                    }
                }
            }
        }
        val center = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot.center.x
        val action = compose.onNodeWithTag("action")
        repeat(2) {
            val filename = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
            val count = compose.onNodeWithText("2 / 12").fetchSemanticsNode().boundsInRoot
            assertEquals(center, (filename.left + count.right) / 2f, 1f)
            assertTrue(count.right < action.fetchSemanticsNode().boundsInRoot.left)
            action.performTouchInput { click() }
            compose.runOnIdle { assertEquals(it == 0, selected) }
        }
    }
}
