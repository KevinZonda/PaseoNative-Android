package com.kevinzonda.paseo

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.composer.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhotoEditorTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dismiss() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun source(): PhotoSource {
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint().apply { color = Color.BLUE }
        canvas.drawRect(0f, 0f, 320f, 240f, paint)
        paint.color = Color.RED
        canvas.drawRect(320f, 240f, 640f, 480f, paint)
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        return PhotoSource("fixture.png", "image/png", stream.toByteArray())
    }

    @Test fun galleryEditSelectsTheImageAndWaitsForAdd() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(context.hasAttachmentPermission(android.Manifest.permission.READ_MEDIA_IMAGES))
        val resolver = context.contentResolver
        val original = source()
        val name = "editor-${uuid()}.png"
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, original.mime)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(original.bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            var result: List<PendingFile>? = null
            compose.setContent {
                if (mounted) AttachmentPicker(FILE_LIMIT, 0, {}, emptyList()) { selected, captures, edits ->
                    result = context.stageAttachments(emptyList(), selected, captures, edits)
                }
            }
            fun press(description: String) {
                compose.waitUntil(15000) {
                    compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription(description).performClick()
            }
            press(name)
            press(ui("编辑图片"))
            press(ui("裁切"))
            compose.onNodeWithText("1:1").performClick()
            compose.onNodeWithText(ui("完成")).performClick()
            compose.waitUntil(15000) {
                compose.onAllNodesWithContentDescription(ui("第 {0} 项，取消选择 {1}", 1, name))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            press(ui("返回"))
            compose.onNodeWithText(ui("添加 ({0})", 1)).assertIsDisplayed()
            compose.runOnIdle { assertNull(result) }
            compose.onNodeWithText(ui("添加 ({0})", 1)).performClick()
            compose.waitUntil(15000) { result != null }
            val photo = result!!.single() as PendingFile.Photo
            val bytes = photo.data.bytes64()
            val cropped = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertEquals(480, cropped.width)
            assertEquals(480, cropped.height)
            assertArrayEquals(original.bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun cropRotationAndSolidCoverAreBakedIntoBothSendPaths() = runBlocking {
        val image = PhotoCanvas(source())
        val editor = PhotoWorkspace(image, null)
        val cover = PhotoMark(PhotoTool.Cover, listOf(Offset(100f, 100f), Offset(200f, 200f)),
            Color.BLACK, 4f)
        editor.history.apply(PhotoFrame(Rect(0f, 0f, 320f, 240f), marks = listOf(cover)))
        editor.turn()
        val file = image.export(editor.history.snapshot(), 3 * FILE_MIB)
        val data = file.data.bytes64()
        val output = BitmapFactory.decodeByteArray(data, 0, data.size)
        assertEquals(240, output.width)
        assertEquals(320, output.height)
        assertEquals(Color.BLUE, output.getPixel(12, 12))
        assertEquals(Color.BLACK, output.getPixel(90, 150))
        val again = PhotoWorkspace(PhotoCanvas(file.edit!!.source), file.edit)
        again.history.undo()
        assertEquals(0, again.frame.turns)
        assertEquals(cover, again.frame.marks.single())
        again.history.undo()
        assertEquals(again.history.original, again.frame)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val staged = ctx.stageAttachments(emptyList(), listOf("fixture"), emptyList(), mapOf("fixture" to file))
        val inline = packageAttachments(staged, false, { error("unexpected read") }) { _, _, _ -> error("upload") }
        assertEquals(file.data, inline.first.getJSONObject(0).getString("data"))
        var uploaded = false
        packageAttachments(staged, true, { error("unexpected read") }) { _, mime, bytes ->
            assertEquals("image/png", mime)
            assertArrayEquals(data, bytes)
            uploaded = true
            json()
        }
        assertTrue(uploaded)
    }

    @Test fun tappingArrowWingLeavesCoverInExport() {
        val state = PhotoWorkspace(PhotoCanvas(source()), null)
        val mask = PhotoMark(PhotoTool.Cover, listOf(Offset(248f, 176f), Offset(392f, 304f)), Color.BLACK, 12f)
        val arrow = PhotoMark(PhotoTool.Arrow, listOf(Offset(136f, 213.6f), Offset(368f, 213.6f)), Color.RED, 12f)
        state.history.apply(state.frame.copy(marks = listOf(mask, arrow)))
        state.choose(PhotoTool.Eraser)
        state.zoom = 2f
        compose.setContent { if (mounted) PhotoEditorContent(state, {}, {}) }
        compose.onNodeWithContentDescription(ui("图片编辑画布")).performTouchInput { click(center) }
        val frames = compose.runOnIdle {
            assertEquals(listOf(mask), state.frame.marks)
            state.history.snapshot()
        }
        val bytes = runBlocking { state.image.export(frames, 3 * FILE_MIB).data.bytes64() }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(Color.BLACK, bitmap.getPixel(320, 240))
    }

    @Test fun tappingNearCropHandleDoesNotResizeOrCreateUndoStep() {
        val state = PhotoWorkspace(PhotoCanvas(source()), null)
        state.choose(PhotoTool.Crop)
        compose.setContent { if (mounted) PhotoEditorContent(state, {}, {}) }
        compose.onNodeWithContentDescription(ui("图片编辑画布")).performTouchInput {
            val scale = state.fitScale(state.viewSize)
            val nearCorner = center - Offset(320f, 240f) * scale + Offset(16f, 16f)
            click(nearCorner)
            swipe(nearCorner, nearCorner + Offset(1f, 1f), 100)
        }
        compose.runOnIdle {
            assertFalse(state.history.canUndo)
            assertEquals(state.image.full, state.frame.crop)
        }
    }

    @Test fun toolbarTextIsCenteredInThePannedRotatedView() {
        val state = PhotoWorkspace(PhotoCanvas(source()), null)
        state.preset(1f)
        state.turn()
        state.choose(PhotoTool.Text)
        compose.setContent { if (mounted) PhotoEditorContent(state, {}, {}) }
        val expected = compose.runOnIdle {
            val view = state.viewSize
            val horizontal = view.width <= view.height
            val travel = view.minDimension * .75f
            state.pinch(view, view.center, if (horizontal) Offset(-travel, 0f) else Offset(0f, -travel), 4f)
            state.frame.crop.center + if (horizontal) Offset(0f, -90f) else Offset(90f, 0f)
        }
        compose.onNodeWithText(ui("添加文字")).performClick()
        compose.runOnIdle {
            assertTrue((state.lettering!!.start - expected).getDistance() < .1f)
        }
    }

    @Test fun eraserDragKeepsTheUnderlyingMaskAndUndoPreservesTheView() {
        val state = PhotoWorkspace(PhotoCanvas(source()), null)
        state.preset(1f)
        val crop = state.frame.crop
        val mask = PhotoMark(PhotoTool.Cover, listOf(crop.topLeft, crop.bottomRight), Color.BLACK, 1f)
        val dot = PhotoMark(PhotoTool.Pen, listOf(crop.center), Color.RED, 12f)
        state.history.apply(state.frame.copy(marks = listOf(mask, dot)))
        state.choose(PhotoTool.Eraser)
        compose.setContent { if (mounted) PhotoEditorContent(state, {}, {}) }
        val canvas = compose.onNodeWithContentDescription(ui("图片编辑画布"))
        canvas.performTouchInput { swipe(center, center + Offset(80f, 0f), 260) }
        val pan = Offset(12f, 0f)
        compose.runOnIdle {
            assertEquals(listOf(mask), state.frame.marks)
            state.zoom = 2f
            state.pan = pan
        }
        fun step(name: String) = compose.onNodeWithContentDescription(ui(name)).performClick()
        fun checkView() {
            assertEquals(2f, state.zoom, .01f)
            assertEquals(pan, state.pan)
            assertEquals(1f, state.ratio, .01f)
        }
        step("撤销")
        compose.runOnIdle {
            assertEquals(listOf(mask, dot), state.frame.marks)
            checkView()
        }
        step("重做")
        compose.runOnIdle {
            assertEquals(listOf(mask), state.frame.marks)
            checkView()
        }
        repeat(3) { step("撤销") }
        compose.runOnIdle {
            assertEquals(state.history.original, state.frame)
            assertEquals(1f, state.zoom, .01f)
            assertEquals(Offset.Zero, state.pan)
            assertEquals(0f, state.ratio, .01f)
        }
    }

    @Test fun toolsUndoPinchAndDragTextInImageCoordinates() {
        val state = PhotoWorkspace(PhotoCanvas(source()), null)
        compose.setContent {
            if (mounted) PhotoEditorContent(state, {}, {})
        }
        val canvas = compose.onNodeWithContentDescription(ui("图片编辑画布"))
        fun tool(name: String) = compose.onNodeWithContentDescription(ui(name)).performClick()
        fun draw() = canvas.performTouchInput { swipe(center - Offset(70f, 50f), center + Offset(70f, 50f), 260) }
        draw()
        compose.runOnIdle { assertEquals(PhotoTool.Pen, state.frame.marks.single().tool) }
        tool("撤销")
        compose.runOnIdle { assertTrue(state.frame.marks.isEmpty()) }
        tool("重做")
        tool("橡皮擦")
        canvas.performTouchInput { click() }
        compose.runOnIdle { assertTrue(state.frame.marks.isEmpty()) }
        tool("箭头")
        draw()
        tool("图形")
        draw()
        tool("切换矩形或椭圆")
        draw()
        tool("遮挡")
        draw()
        compose.onNodeWithText(ui("实色遮挡")).performClick()
        draw()
        compose.runOnIdle {
            assertEquals(listOf(PhotoTool.Arrow, PhotoTool.Box, PhotoTool.Oval, PhotoTool.Mosaic, PhotoTool.Cover),
                state.frame.marks.map { it.tool })
        }
        tool("裁切")
        compose.onNodeWithText("1:1").performClick()
        tool("旋转")
        compose.runOnIdle {
            assertEquals(1, state.frame.turns)
            assertEquals(state.frame.crop.width, state.frame.crop.height, .01f)
        }
        tool("文字")
        canvas.performTouchInput { click() }
        compose.onNode(hasSetTextAction()).performTextInput("Check")
        compose.onAllNodesWithText(ui("完成")).onLast().performClick()
        compose.waitUntil(5000) { state.frame.marks.last().tool == PhotoTool.Text }
        val before = state.frame.marks.last().start
        canvas.performTouchInput { swipe(center, center + Offset(100f, 0f), 260) }
        compose.runOnIdle { assertTrue(state.frame.marks.last().start.y < before.y) }
        tool("画笔")
        val count = state.frame.marks.size
        canvas.performTouchInput {
            down(0, center - Offset(60f, 0f))
            down(1, center + Offset(60f, 0f))
            updatePointerBy(0, Offset(-60f, 0f))
            updatePointerBy(1, Offset(60f, 0f))
            move()
            up(0)
            up(1)
        }
        compose.runOnIdle {
            assertTrue(state.zoom > 1f)
            assertEquals(count, state.frame.marks.size)
        }
        tool("恢复原图")
        compose.runOnIdle { assertEquals(state.history.original, state.frame) }
    }

    @Test fun annotatedReplyPreservesDraftAndRejectsAFullOrBusyQueue() {
        val draft = QueueDraft("keep this", mutableStateListOf())
        val file = PendingFile.Photo("annotated.png", "image/png", source().bytes.b64())
        draft.withdrawing = true
        assertThrows(IllegalStateException::class.java) { draft.attachAnnotation(file) }
        assertTrue(draft.files.isEmpty())
        draft.withdrawing = false
        draft.attachAnnotation(file)
        assertTrue(draft.annotated)
        assertFalse(draft.restored)
        assertEquals("keep this", draft.editor.text)
        assertSame(file, draft.files.single())
        repeat(FILE_LIMIT - 1) { draft.files.add(file) }
        assertThrows(IllegalStateException::class.java) { draft.attachAnnotation(file) }
        assertEquals(FILE_LIMIT, draft.files.size)
    }

    @Test fun exportFitsTheRemainingBudgetAndReopensFromTheOriginal() = runBlocking {
        val random = kotlin.random.Random(42)
        val pixels = IntArray(960 * 720) { random.nextInt() or Color.BLACK }
        val bitmap = Bitmap.createBitmap(pixels, 960, 720, Bitmap.Config.ARGB_8888)
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        val source = PhotoSource("noise.png", "image/png", stream.toByteArray())
        val image = PhotoCanvas(source)
        val frame = PhotoFrame(image.full, marks = listOf(
            PhotoMark(PhotoTool.Mosaic, listOf(Offset(100f, 100f), Offset(500f, 400f)), Color.BLACK, 6f),
            PhotoMark(PhotoTool.Text, listOf(image.full.center), Color.WHITE, 36f, text = "Review"),
        ))
        val frames = listOf(PhotoFrame(image.full), frame)
        val budget = 96 * 1024
        val compressed = image.export(frames, budget)
        val data = compressed.data.bytes64()
        assertTrue(data.size <= budget)
        assertTrue(BitmapFactory.decodeByteArray(data, 0, data.size).width < 960)
        assertEquals("image/jpeg", compressed.mime)
        assertArrayEquals(source.bytes, compressed.edit!!.source.bytes)
        assertEquals(frame, compressed.edit!!.frames.last())
        val error = runCatching { image.export(frames, 1800) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(ui("图片总量过大，请减少附件"), error?.message)
    }

    @Test fun draftEditReplacesOnlyTheSelectedFileAndCanBeReopened() {
        val source = source()
        val old = PendingFile.Photo(source.name, source.mime, source.bytes.b64())
        val files = mutableStateListOf<PendingFile>(PendingFile.Photo("other.png", source.mime, old.data), old)
        compose.setContent {
            if (mounted) Box(Modifier.fillMaxSize()) {
                ComposerFiles(files, true, false, false, {}, replace = { file, next ->
                    files[files.indexOf(file)] = next
                }) { error("unexpected removal") }
            }
        }
        fun awaitButton(name: String) {
            compose.waitUntil(15000) {
                compose.onAllNodesWithContentDescription(ui(name)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(ui(name)).performClick()
        }
        awaitButton(source.name)
        awaitButton("编辑图片")
        awaitButton("箭头")
        compose.onNodeWithContentDescription(ui("图片编辑画布")).performTouchInput {
            swipe(center, center + Offset(70f, 50f), 260)
        }
        compose.onNodeWithText(ui("完成")).performClick()
        compose.waitUntil(15000) { files[1] !== old }
        assertEquals("other.png", files[0].name)
        val edited = files[1] as PendingFile.Photo
        assertNotEquals(old.data, edited.data)
        assertEquals(PhotoTool.Arrow, edited.edit!!.frames.last().marks.single().tool)
        awaitButton("编辑图片")
        awaitButton("撤销")
        awaitButton("取消")
        compose.onNodeWithText(ui("放弃未保存的修改？")).assertIsDisplayed()
        compose.onNodeWithText(ui("取消")).performClick()
        awaitButton("重做")
        awaitButton("取消")
        compose.onNodeWithText(ui("放弃未保存的修改？")).assertDoesNotExist()
        awaitButton("编辑图片")
        awaitButton("撤销")
        awaitButton("取消")
        compose.onNodeWithText(ui("放弃")).performClick()
        compose.onNodeWithContentDescription(ui("图片编辑画布")).assertDoesNotExist()
        compose.runOnIdle { assertSame(edited, files[1]) }
    }
}
