package com.kevinzonda.paseo.feature.composer

import android.graphics.Paint
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.MediaPreviewDialog
import com.kevinzonda.paseo.feature.media.previewPill
import com.kevinzonda.paseo.navigation.islandMotion
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

private val cropIcon by glyph("crop", "M6 3v13q0 2 2 2h13 M3 6h13q2 0 2 2v13")
private val arrowIcon by glyph("arrow-up-right", "M5 19 19 5 M7 5h12v12")
private val boxIcon by glyph("box-outline", "M4 5h16v14H4Z")
private val eraserIcon by glyph("eraser", "M3 14 14 3l7 7-10 11H9Z M9 8l7 7 M11 21h10")
private val swatches = listOf(0xfffa4849, 0xffffac29, 0xff36cc78, 0xff408aff, 0xff995aff, 0xffffffff, 0xff000000)
    .map { it.toInt() }

@Composable
internal fun PhotoEditor(
    edit: PhotoEdit?,
    budget: Int,
    load: () -> PhotoSource,
    cancel: () -> Unit,
    restore: () -> PhotoEdit? = { edit },
    save: suspend (PendingFile.Photo) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deliver by rememberUpdatedState(save)
    var busy by remember { mutableStateOf(false) }
    val state by produceState<PhotoWorkspace?>(null) {
        try {
            value = withContext(Dispatchers.IO) {
                val previous = restore()
                PhotoWorkspace(PhotoCanvas(previous?.source ?: load()), previous)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, (e as? IllegalArgumentException)?.message ?: ui("无法编辑此图片"),
                Toast.LENGTH_SHORT).show()
            cancel()
        }
    }
    val editor = state
    var discard by remember { mutableStateOf(false) }
    fun requestClose() {
        if (busy) return
        if (editor?.history?.hasChanges == true) discard = true else cancel()
    }
    MediaPreviewDialog(::requestClose) {
        if (editor == null || busy) {
            Spinner(Modifier.align(Alignment.Center), color = Color.White)
        } else {
            PhotoEditorContent(editor, ::requestClose) {
                if (busy) return@PhotoEditorContent
                if (!editor.history.hasChanges) {
                    cancel()
                    return@PhotoEditorContent
                }
                busy = true
                val frames = editor.history.snapshot()
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.Default) { editor.image.export(frames, budget) }
                        ensureActive()
                        deliver(result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Toast.makeText(context, e.message ?: ui("无法编辑此图片"), Toast.LENGTH_LONG).show()
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }
    if (discard && editor != null) {
        Confirm(ui("放弃未保存的修改？"), editor.image.source.name, { discard = false },
            ui("放弃"), dangerous = true, submit = cancel)
    }
}

@Composable
internal fun PhotoEditorContent(state: PhotoWorkspace, cancel: () -> Unit, finish: () -> Unit) {
    val history = state.history
    val backdrop = rememberCouiBackdrop()
    val motion = LocalMotion.current
    Box(Modifier.fillMaxSize().background(Color(0xff101113)).safeDrawingPadding()) {
        // The opaque canvas covers this solid source. Only the 58dp toolbar samples it.
        if (canRenderGlass(LocalGlassLevel.current)) {
            Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp + 8.dp + DockCaptureMargin)
                .couiBackdrop(backdrop).background(palette.surface))
        }
        Column(Modifier.fillMaxSize().background(Color(0xff101113)).padding(horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                FloatingAction(I.Close, ui("取消"), Modifier.previewPill(), Color.White, cancel)
                Row(Modifier.previewPill()) {
                    fun resetView() { state.ratio = 0f; state.fit() }
                    fun step(change: () -> Unit) {
                        val before = history.frame
                        change()
                        if (before.crop != history.frame.crop || before.turns != history.frame.turns) resetView()
                    }
                    EditorButton(I.Undo, ui("撤销"), history.canUndo) { step(history::undo) }
                    EditorButton(I.Undo, ui("重做"), history.canRedo, mirror = true) { step(history::redo) }
                    EditorButton(I.Restore, ui("恢复原图"), history.frame != history.original) {
                        history.apply(history.original)
                        resetView()
                    }
                }
                Box(Modifier.floatingClick(click = finish).background(accent, CircleShape)
                    .padding(horizontal = 16.dp).height(44.dp), contentAlignment = Alignment.Center) {
                    Text(ui("完成"), color = palette.onPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                PhotoDrawing(state, Modifier.fillMaxSize().padding(10.dp))
                if (state.zoom > 1f) {
                    Text("${(state.zoom * 100).toInt()}%", Modifier.align(Alignment.TopEnd)
                        .tactile { state.fit() }.previewPill().padding(12.dp, 8.dp)
                        .semantics { contentDescription = ui("适应屏幕") }, color = Color.White, fontSize = 13.sp)
                }
            }
            val group = state.tool.group()
            AnimatedContent(
                targetState = group,
                transitionSpec = {
                    if (motion) (slideInVertically(tween(PaseoMotion.Move)) { it / 2 } +
                        fadeIn(tween(PaseoMotion.Fade))).togetherWith(fadeOut(tween(90))).using(null)
                    else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                },
                label = "Photo tool options",
            ) { tool ->
                Row(Modifier.padding(vertical = 8.dp).previewPill().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp).height(46.dp),
                    verticalAlignment = Alignment.CenterVertically) { PhotoOptions(state, tool) }
            }
            Row(
                Modifier.padding(bottom = 8.dp).widthIn(max = 470.dp).fillMaxWidth()
                    .islandMotion().glass(backdrop, 32.dp, LocalGlassLevel.current).padding(5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                @Composable fun RowScope.tool(kind: PhotoTool, icon: ImageVector, label: String) {
                    val selected = group == kind
                    val tint by animateColorAsState(if (selected) accent else ink,
                        tween(if (motion) PaseoMotion.Fade else 0), label = "Tool tint")
                    Box(Modifier.weight(1f).height(48.dp).tactile { state.choose(kind) }
                        .semantics { this.selected = selected; role = Role.Button },
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(44.dp).background(tint.copy(if (selected) .16f else 0f), CircleShape))
                        Icon(icon, label, Modifier.size(22.dp), tint)
                    }
                }
                tool(PhotoTool.Crop, cropIcon, ui("裁切"))
                tool(PhotoTool.Pen, I.Edit, ui("画笔"))
                tool(PhotoTool.Arrow, arrowIcon, ui("箭头"))
                tool(PhotoTool.Box, boxIcon, ui("图形"))
                tool(PhotoTool.Text, I.FormatSize, ui("文字"))
                tool(PhotoTool.Mosaic, I.GridView, ui("遮挡"))
            }
        }
    }
    state.lettering?.let { LetteringSheet(state, it) }
}

private fun PhotoTool.group() = when (this) {
    PhotoTool.Eraser -> PhotoTool.Pen
    PhotoTool.Oval -> PhotoTool.Box
    PhotoTool.Cover -> PhotoTool.Mosaic
    else -> this
}

@Composable
private fun EditorButton(icon: ImageVector, label: String, enabled: Boolean, mirror: Boolean = false, tap: () -> Unit) {
    Box(Modifier.size(44.dp).then(if (enabled) Modifier.tactile(tap) else Modifier.semantics { disabled() }),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(21.dp).scale(if (mirror) -1f else 1f, 1f),
            Color.White.copy(if (enabled) 1f else .35f))
    }
}

@Composable
private fun Option(label: String, selected: Boolean, tap: () -> Unit) {
    Box(Modifier.height(42.dp).tactile(tap).semantics { this.selected = selected }
        .padding(vertical = 4.dp).background(if (selected) Color.White.copy(.2f) else Color.Transparent, CircleShape)
        .padding(horizontal = 11.dp), contentAlignment = Alignment.Center) {
        Text(label, color = Color.White, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun PhotoOptions(state: PhotoWorkspace, group: PhotoTool) {
    when (group) {
        PhotoTool.Crop -> {
            Action(I.Refresh, ui("旋转"), tint = Color.White) { state.turn() }
            for ((label, ratio) in listOf(ui("自由") to 0f, "1:1" to 1f, "4:3" to 4/3f,
                "16:9" to 16/9f, "9:16" to 9/16f)) {
                Option(label, state.ratio == ratio) { state.preset(ratio) }
            }
        }
        PhotoTool.Mosaic -> {
            Option(ui("马赛克"), state.tool == PhotoTool.Mosaic) { state.choose(PhotoTool.Mosaic) }
            Option(ui("实色遮挡"), state.tool == PhotoTool.Cover) {
                state.choose(PhotoTool.Cover)
                state.color = android.graphics.Color.BLACK
            }
            if (state.tool == PhotoTool.Cover) ColorChoices(state.color) { state.color = it }
        }
        PhotoTool.Text -> {
            Option(ui("添加文字"), false) { state.editText() }
            ColorChoices(state.color) { state.color = it }
        }
        else -> {
            if (group == PhotoTool.Pen) {
                val erase = state.tool == PhotoTool.Eraser
                Action(eraserIcon, ui("橡皮擦"), tint = if (erase) Color(0xff64afff) else Color.White) {
                    state.choose(if (erase) PhotoTool.Pen else PhotoTool.Eraser)
                }
            }
            if (group == PhotoTool.Box) {
                val oval = state.tool == PhotoTool.Oval
                Action(if (oval) I.Circle else boxIcon, ui("切换矩形或椭圆"), tint = Color.White) {
                    state.choose(if (oval) PhotoTool.Box else PhotoTool.Oval)
                }
            }
            if (state.tool == PhotoTool.Eraser)
                Text(ui("每次只擦除最上层的一条标注"), Modifier.padding(horizontal = 12.dp),
                    color = Color.White, fontSize = 13.sp)
            else {
                Box(Modifier.size(40.dp).tactile { state.thickness = (state.thickness + 1) % 3 }
                    .semantics { contentDescription = ui("切换粗细") }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size((6 + 5 * state.thickness).dp).background(Color.White, CircleShape))
                }
                ColorChoices(state.color) { state.color = it }
            }
        }
    }
}

@Composable
private fun ColorChoices(color: Int, choose: (Int) -> Unit) {
    val names = listOf(ui("红色"), ui("橙色"), ui("绿色"), ui("蓝色"), ui("紫色"), ui("白色"), ui("黑色"))
    swatches.forEachIndexed { i, rgb ->
        Box(Modifier.size(36.dp, 44.dp).tactile { choose(rgb) }
            .semantics { contentDescription = names[i]; selected = color == rgb },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (color == rgb) 26.dp else 21.dp).background(Color(rgb), CircleShape)
                .border(if (color == rgb) 2.dp else 1.dp, Color.White.copy(if (color == rgb) 1f else .42f), CircleShape))
            if (color == rgb) Icon(I.Check, null, Modifier.size(15.dp), if (i == 5) Color.Black else Color.White)
        }
    }
}

@Composable
private fun LetteringSheet(state: PhotoWorkspace, initial: PhotoMark) {
    var mark by remember(initial) { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    Sheet(ui("文字"), { state.lettering = null }) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(mark.text, ui("输入文字"), Modifier.focusRequester(focus), multi = true) {
                mark = mark.copy(text = it.take(300))
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Row(Modifier.previewPill().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                ColorChoices(mark.color) { mark = mark.copy(color = it) }
            }
            Row(Modifier.previewPill(), verticalAlignment = Alignment.CenterVertically) {
                for ((name, size) in listOf(ui("小") to 14f, ui("中") to 22f, ui("大") to 36f)) {
                    Option(name, mark.width == size * state.unit) { mark = mark.copy(width = size * state.unit) }
                }
                if (state.editing >= 0) Action(I.DeleteOutline, ui("删除"), tint = Color.White) {
                    state.commitText(mark.copy(text = ""))
                }
            }
            Cta(ui("完成"), mark.text.isNotBlank()) { state.commitText(mark) }
        }
    }
}

@Composable
private fun PhotoDrawing(state: PhotoWorkspace, modifier: Modifier) {
    Canvas(modifier.clipToBounds().semantics { contentDescription = ui("图片编辑画布") }
        .onSizeChanged { state.viewSize = it.toSize() }
        .pointerInput(state, state.tool) { photoGestures(state) }) {
        val scale = state.fitScale(size) * state.zoom
        val frame = state.frame
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        canvas.translate(center.x + state.pan.x, center.y + state.pan.y)
        canvas.scale(scale, scale)
        canvas.rotate(frame.turns * 90f)
        canvas.translate(-state.area.center.x, -state.area.center.y)
        state.image.draw(canvas, frame, state.cropMode)
        if (state.cropMode) {
            val crop = frame.crop
            val rect = crop.androidRect()
            val shade = canvas.save()
            canvas.clipOutRect(rect)
            canvas.drawColor(0x99000000.toInt())
            canvas.restoreToCount(shade)
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = android.graphics.Color.WHITE
                strokeWidth = 1.dp.toPx() / scale
            }
            canvas.drawRect(rect, pen)
            pen.alpha = 130
            for (i in 1..2) {
                val x = crop.left + crop.width * i / 3f
                val y = crop.top + crop.height * i / 3f
                canvas.drawLine(x, crop.top, x, crop.bottom, pen)
                canvas.drawLine(crop.left, y, crop.right, y, pen)
            }
            pen.alpha = 255
            pen.style = Paint.Style.FILL
            for (p in listOf(crop.topLeft, crop.topRight, crop.bottomLeft, crop.bottomRight))
                canvas.drawCircle(p.x, p.y, 6.dp.toPx() / scale, pen)
        }
        canvas.restoreToCount(save)
    }
}
