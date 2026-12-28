package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.menu.ProvideCouiMenuBackdrop
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.green
import com.kevinzonda.paseo.feature.composer.AttachmentGrid
import com.kevinzonda.paseo.feature.composer.GalleryAccess
import com.kevinzonda.paseo.feature.composer.GalleryItem
import com.kevinzonda.paseo.feature.composer.localGalleryLoader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AttachmentGridTest {
    @get:Rule val compose = createComposeRule()
    private val loader = localGalleryLoader(InstrumentationRegistry.getInstrumentation().targetContext)
    private val files = listOf("a", "b").map { GalleryItem(it, it, "text/plain", 1L) }
    private val actions = mutableListOf<String>()
    private var selected by mutableStateOf(emptyList<String>())
    private var working by mutableStateOf(false)
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        loader.shutdown()
    }

    private fun show(
        motion: Boolean, recent: List<GalleryItem> = emptyList(), glass: Int = 0,
        recoverable: List<GalleryItem> = emptyList(),
    ) {
        compose.setContent {
            @Composable
            fun Grid() {
                AttachmentGrid(
                    list = rememberLazyListState(), items = recent,
                    access = if (recent.isEmpty()) GalleryAccess.None else GalleryAccess.Full,
                    loading = false, failed = false, retry = {}, loader = loader, selected = selected,
                    expanded = false, changeSize = {}, modifier = Modifier,
                    backdrop = rememberCouiBackdrop(), close = {}, preview = {}, authorize = {},
                    toggle = { selected = if (it in selected) selected - it else selected + it },
                    system = { actions += "gallery" }, files = { actions += "files" },
                    shoot = { actions += "camera" }, selectedInfo = files.filter { it.uri in selected },
                    glass = glass, notice = null, working = working, recoverable = recoverable,
                    confirm = { actions += "confirm" },
                )
            }
            if (mounted) CompositionLocalProvider(LocalMotion provides motion) {
                if (glass == 0) Grid()
                else ProvideCouiMenuBackdrop(isolateContent = false) { source ->
                    Box(source.fillMaxSize().background(Color(0xff203149)))
                    Grid()
                }
            }
        }
    }

    private fun checkCorners() {
        val top = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.top.toInt()
        val frame = compose.onRoot().captureToImage().toPixelMap()
        val dp = compose.density.density
        // Just outside the rounded list, the header should continue on both sides.
        for (x in listOf((4 * dp).toInt(), frame.width - 1 - (4 * dp).toInt())) {
            val header = frame[x, top - (3 * dp).toInt()]
            val corner = frame[x, top + dp.toInt()]
            assertEquals(header.red, corner.red, .05f)
            assertEquals(header.green, corner.green, .05f)
            assertEquals(header.blue, corner.blue, .05f)
        }
    }

    @Test fun emptyGalleryCornersContinueTheHeader() {
        show(motion = false, glass = 1)
        checkCorners()
    }

    @Test fun galleryCornersStayWithTheHeaderWhileScrolling() {
        val recent = (1..30).map { GalleryItem("demo:$it", "photo-$it", "image/png", 1L) }
        show(motion = false, recent = recent, glass = 2)
        checkCorners()
        compose.onNode(hasScrollAction()).performScrollToIndex(2)
        checkCorners()
    }

    @Test fun recentItemsStartAtTopLeftAndWrapAfterThree() {
        val recent = (1..5).map { GalleryItem("demo:$it", "photo-$it", "image/png", 1L) }
        show(motion = false, recent = recent)
        checkCorners()
        compose.onNodeWithContentDescription(ui("拍照")).assertDoesNotExist()
        fun box(n: Int) = compose.onNodeWithContentDescription(ui("选择 {0}", "photo-$n"))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val first = box(1)
        assertEquals(first.top, box(2).top, 1f)
        assertEquals(first.top, box(3).top, 1f)
        assertEquals(first.left, box(4).left, 1f)
        assertEquals(box(2).left, box(5).left, 1f)
        org.junit.Assert.assertTrue(box(4).top > first.bottom)
    }

    @Test fun shortcutsAreActionsAndDragsDoNotLaunchPickers() {
        show(motion = true)
        compose.onNodeWithText(ui("允许访问")).assertIsDisplayed()
        val gallery = compose.onNodeWithText(ui("相册"))
        gallery.performTouchInput {
            down(center)
            moveBy(Offset(width.toFloat(), 0f))
            moveTo(center)
            up()
        }
        compose.runOnIdle { assertEquals(emptyList<String>(), actions) }
        for (title in listOf(ui("相册"), ui("文件"), ui("相机"))) {
            compose.onNodeWithText(title)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .performTouchInput { click() }
        }
        compose.runOnIdle { assertEquals(listOf("gallery", "files", "camera"), actions) }
    }

    @Test fun removingLastItemDisablesTheExitingTrayAndAllowsReselection() {
        show(motion = true)
        compose.runOnIdle { selected = listOf("a") }
        compose.onNodeWithText(ui("添加 ({0})", 1)).assertIsDisplayed()
        compose.runOnIdle { selected = listOf("a", "b") }
        compose.onNodeWithText(ui("添加 ({0})", 2)).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("移除 {0}", "b")).performClick()
        val remove = compose.onNodeWithContentDescription(ui("移除 {0}", "a"))
        val point = remove.fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        remove.performClick()
        compose.mainClock.advanceTimeBy(48)
        remove.assertDoesNotExist()
        compose.onRoot().performTouchInput { click(point) }
        compose.runOnIdle {
            assertEquals(emptyList<String>(), selected)
            selected = listOf("b")
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription(ui("移除 {0}", "b")).assertIsDisplayed()
        compose.onNodeWithText(ui("添加 ({0})", 1)).performClick()
        compose.runOnIdle { assertEquals(listOf("confirm"), actions) }
    }

    @Test fun reducedMotionKeepsSelectionAndActionsUsable() {
        show(motion = false)
        compose.runOnIdle { selected = listOf("a") }
        compose.onNodeWithContentDescription(ui("移除 {0}", "a")).performClick()
        compose.onNodeWithText(ui("添加 ({0})", 1)).assertDoesNotExist()
        compose.onNodeWithText(ui("文件")).performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("files"), actions) }
    }

    @Test fun importingDisablesSelectionAndExternalActionsButKeepsCloseAndProgress() {
        selected = listOf("a")
        val image = GalleryItem("demo:photo", "photo.jpg", "image/jpeg", 1L)
        show(motion = false, recent = listOf(image))
        compose.runOnIdle { working = true }
        val controls = listOf(
            compose.onNodeWithText(ui("相册")),
            compose.onNodeWithText(ui("文件")),
            compose.onNodeWithText(ui("相机")),
            compose.onNodeWithContentDescription(ui("选择 {0}", image.name)),
            compose.onNodeWithContentDescription(ui("移除 {0}", "a")),
        )
        controls.forEach { it.assertIsNotEnabled().performTouchInput { click() } }
        compose.onNodeWithContentDescription(ui("关闭附件")).assertIsEnabled().assertHasClickAction()
        compose.onNodeWithContentDescription(ui("正在处理附件…")).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(emptyList<String>(), actions)
            assertEquals(listOf("a"), selected)
            working = false
        }
        controls.forEach { it.assertIsEnabled().assertHasClickAction() }
    }

    @Test fun deselectedCaptureCanBePickedAgainWithoutGalleryAccessOrAutoConfirm() {
        val photo = GalleryItem("demo:capture", "camera.jpg", "image/jpeg", 10L)
        selected = listOf(photo.uri)
        show(motion = false, recoverable = listOf(photo))
        compose.onNodeWithContentDescription(ui("第 {0} 项，取消选择 {1}", 1, photo.name)).performClick()
        compose.onNodeWithText(ui("添加 ({0})", 1)).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("选择 {0}", photo.name)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(photo.uri), selected)
            assertEquals(emptyList<String>(), actions)
        }
        compose.onNodeWithText(ui("添加 ({0})", 1)).performClick()
        compose.runOnIdle { assertEquals(listOf("confirm"), actions) }
    }
}
