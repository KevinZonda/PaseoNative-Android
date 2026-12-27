package com.kevinzonda.paseo

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.itos.coui.shape.CouiShape
import kotlinx.coroutines.*

internal enum class BlockGlyph(private val source: String) {
    Wrap("自动换行"),
    Numbers("行号"),
    Copy("复制原文"),
    Full("全屏阅读"),
    Close("退出全屏"),
    Pin("固定首列");

    val label get() = ui(source)
}

@Composable
internal fun BlockButton(glyph: BlockGlyph, active: Boolean? = null, click: () -> Unit) {
    val color = if (active == true) accent else muted
    Box(
        Modifier.size(44.dp)
            .semantics {
                contentDescription = glyph.label
                if (active != null) selected = active
            }
            .clip(CouiShape(14.dp))
            .clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(21.dp)) {
            val stroke = Stroke(width = 1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            scale(size.width / 24f, pivot = Offset.Zero) {
                fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                    drawLine(color, Offset(x1, y1), Offset(x2, y2), stroke.width, StrokeCap.Round)
                when (glyph) {
                    BlockGlyph.Copy -> {
                        drawRoundRect(
                            color,
                            Offset(8f, 8f),
                            Size(12f, 13f),
                            CornerRadius(2f),
                            style = stroke,
                        )
                        drawPath(
                            Path().apply {
                                moveTo(5f, 16f)
                                quadraticTo(3f, 16f, 3f, 14f)
                                lineTo(3f, 5f)
                                quadraticTo(3f, 3f, 5f, 3f)
                                lineTo(14f, 3f)
                                quadraticTo(16f, 3f, 16f, 5f)
                            },
                            color,
                            style = stroke,
                        )
                    }
                    BlockGlyph.Full ->
                        for (i in 0..3) rotate(90f * i, Offset(12f, 12f)) {
                            line(4f, 9f, 4f, 4f)
                            line(4f, 4f, 9f, 4f)
                        }
                    BlockGlyph.Close -> {
                        line(5f, 5f, 19f, 19f)
                        line(5f, 19f, 19f, 5f)
                    }
                    BlockGlyph.Numbers -> {
                        line(9f, 3f, 6f, 21f)
                        line(18f, 3f, 15f, 21f)
                        line(4f, 9f, 21f, 9f)
                        line(3f, 15f, 20f, 15f)
                    }
                    BlockGlyph.Wrap -> {
                        line(3f, 5f, 20f, 5f)
                        line(3f, 18f, 7f, 18f)
                        drawPath(
                            Path().apply {
                                moveTo(3f, 11f)
                                lineTo(17f, 11f)
                                cubicTo(22f, 11f, 22f, 18f, 17f, 18f)
                                lineTo(12f, 18f)
                            },
                            color,
                            style = stroke,
                        )
                        line(15f, 15f, 12f, 18f)
                        line(12f, 18f, 15f, 21f)
                    }
                    BlockGlyph.Pin -> {
                        drawRoundRect(
                            color,
                            Offset(3f, 4f),
                            Size(18f, 16f),
                            CornerRadius(2f),
                            style = stroke,
                        )
                        line(9f, 4f, 9f, 20f)
                        drawRect(color.copy(alpha = .18f), Offset(4f, 5f), Size(4f, 14f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun BlockLabel(text: String, modifier: Modifier = Modifier, color: Color = muted) =
    BasicText(
        text,
        modifier,
        style = TextStyle(color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )

@Composable
internal fun BlockFooter(label: String, click: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        BlockLabel(label, color = accent)
    }
}

// Android shows the system clipboard preview on supported builds. Keep clipboard work behind
// explicit taps and avoid binder failures for multi-megabyte generated source files.
@Composable
internal fun rememberBlockCopy(source: String): (BlockCopyFormat) -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    return { format ->
        scope.launch {
            try {
                require(source.length <= BLOCK_CLIP_LIMIT)
                val text =
                    if (format == BlockCopyFormat.Markdown) source
                    else withContext(blockWorkers) { exportBlockTable(source, format) }
                require(text.length <= BLOCK_CLIP_LIMIT)
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Paseo", text)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                Toast.makeText(context, ui("内容过长，无法复制到剪贴板"), Toast.LENGTH_SHORT).show()
            } catch (_: RuntimeException) {
                Toast.makeText(context, ui("复制失败，请重试"), Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun BlockPanel(
    title: String,
    actions: @Composable RowScope.() -> Unit,
    body: @Composable ColumnScope.(full: Boolean, open: () -> Unit) -> Unit,
) {
    var full by rememberSaveable { mutableStateOf(false) }
    val shape = CouiShape(17.dp)
    val rule = ink.copy(alpha = .09f)
    val background = ink.copy(alpha = .035f).compositeOver(palette.surface)
    @Composable
    fun Surface(reader: Boolean) {
        Column(
            if (reader) Modifier.fillMaxSize().background(background).safeDrawingPadding()
            else
                Modifier.fillMaxWidth().clip(shape).background(background).border(1.dp, rule, shape)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(rule.copy(alpha = .035f))
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BlockLabel(title, Modifier.weight(1f))
                actions()
                BlockButton(if (reader) BlockGlyph.Close else BlockGlyph.Full) { full = !reader }
            }
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(rule))
            body(reader) { full = true }
        }
    }
    Surface(false)
    if (full)
        Dialog(
            onDismissRequest = { full = false },
            properties =
                DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
        ) {
            Surface(true)
        }
}
