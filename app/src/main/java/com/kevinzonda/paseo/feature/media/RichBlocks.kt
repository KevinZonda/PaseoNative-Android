package com.kevinzonda.paseo.feature.media

import android.app.ActivityManager
import android.content.ClipData
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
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
import androidx.core.view.WindowCompat
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.TranscriptBox
import com.kevinzonda.paseo.navigation.BackPane
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.*

internal enum class BlockGlyph(private val source: String) {
    Wrap("自动换行"),
    Numbers("行号"),
    Copy("复制原文"),
    Copied("已复制"),
    Full("全屏阅读"),
    Close("退出全屏"),
    Pin("固定首列");

    val label get() = ui(source)
}

@Composable
internal fun BlockButton(
    glyph: BlockGlyph,
    active: Boolean? = null,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    val color = when {
        !enabled -> muted.copy(alpha = .38f)
        active == true -> accent
        glyph == BlockGlyph.Close -> ink
        else -> muted
    }
    Box(
        Modifier.size(44.dp)
            .semantics {
                contentDescription = glyph.label
                role = Role.Button
                if (active != null) selected = active
                if (!enabled) disabled()
            }
            .then(if (enabled) Modifier.tactile(click) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (active == true || glyph == BlockGlyph.Close)
            Spacer(
                Modifier.size(34.dp).background(
                    if (active == true) palette.primaryContainer else palette.surfaceVariant,
                    CouiShape(16.dp),
                )
            )
        when (glyph) {
            BlockGlyph.Copy, BlockGlyph.Copied -> CopyIcon(glyph == BlockGlyph.Copied, color, 20.dp)
            BlockGlyph.Full -> Icon(I.Fullscreen, null, Modifier.size(20.dp), color)
            BlockGlyph.Close -> Icon(I.Close, null, Modifier.size(20.dp), color)
            else -> BlockToggleIcon(glyph, color)
        }
    }
}

@Composable
internal fun CopyIcon(copied: Boolean, tint: Color, size: Dp) {
    val draw: @Composable (Boolean) -> Unit = { done ->
        Icon(if (done) I.Check else I.ContentCopy, null, Modifier.size(size), if (done) green else tint)
    }
    if (!LocalMotion.current) draw(copied)
    else AnimatedContent(
        targetState = copied,
        transitionSpec = {
            val spec = tween<Float>(PaseoMotion.Fade)
            (fadeIn(spec) + scaleIn(spec, initialScale = .8f)) togetherWith
                (fadeOut(spec) + scaleOut(spec, targetScale = .8f))
        },
        label = "Copy feedback",
    ) { draw(it) }
}

@Composable
internal fun BlockCopyButton(
    copy: BlockCopy,
    enabled: Boolean = true,
    active: Boolean? = null,
    click: () -> Unit = { copy(BlockCopyFormat.Markdown) },
) {
    val done = enabled && active != true && copy.copied
    BlockButton(if (done) BlockGlyph.Copied else BlockGlyph.Copy, active, enabled, click)
}

@Composable
private fun BlockToggleIcon(glyph: BlockGlyph, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = Stroke(width = 1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(color, Offset(x1, y1), Offset(x2, y2), stroke.width, StrokeCap.Round)
            when (glyph) {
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
                else -> Unit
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

// Share one result and timer between the inline and full-screen toolbars for this source.
@Stable
internal class BlockCopy(
    private val scope: CoroutineScope,
    private val write: suspend (BlockCopyFormat) -> Boolean,
) {
    var copied by mutableStateOf(false)
        private set
    private var request: Job? = null

    operator fun invoke(format: BlockCopyFormat) {
        request?.cancel()
        request = scope.launch {
            copied = false
            if (write(format)) {
                copied = true
                delay(1500)
                copied = false
            }
        }
    }
}

// Android shows the system clipboard preview on supported builds. Keep clipboard work behind
// explicit taps and avoid binder failures for multi-megabyte generated source files.
@Composable
internal fun rememberBlockCopy(source: String, onCopied: () -> Unit = {}): BlockCopy {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val notifyCopied by rememberUpdatedState(onCopied)
    return remember(source, context, clipboard, scope) {
        BlockCopy(scope) { format ->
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
                return@BlockCopy false
            } catch (_: RuntimeException) {
                Toast.makeText(context, ui("复制失败，请重试"), Toast.LENGTH_SHORT).show()
                return@BlockCopy false
            }
            notifyCopied()
            true
        }
    }
}

@Composable
private fun BlockToolbar(
    title: String,
    full: Boolean,
    viewport: Dp,
    toggle: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val start = if (full) 6.dp else 14.dp
    Box(
        Modifier.fillMaxWidth()
            .background(if (full) palette.surface else palette.surfaceVariant)
            .padding(start = start, end = 4.dp)
    ) {
        // Keep the close/expand target accessible even in a narrow pane or nested list.
        val actionWidth = (viewport - start - 4.dp - 92.dp).coerceAtLeast(0.dp)
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (full) 52.dp else 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (full) BlockButton(BlockGlyph.Close, click = toggle)
            BasicText(
                title,
                Modifier.weight(1f).padding(start = if (full) 8.dp else 0.dp)
                    .semantics { heading() },
                style = TextStyle(
                    color = if (full) ink else muted,
                    fontSize = if (full) 16.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Inline code and table rows use at most three fixed-size BlockButtons.
            // A zero-range horizontal scroller still publishes a scroll axis and
            // observes accessibility bounds on every transcript scroll.
            val needsScroll = full || with(LocalDensity.current) {
                actionWidth.roundToPx() < 3 * 44.dp.roundToPx()
            }
            val actionsLayout = Modifier.widthIn(max = actionWidth).keepPanelStill()
            Row(
                if (needsScroll) actionsLayout.horizontalScroll(rememberScrollState()) else actionsLayout,
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
            if (!full) BlockButton(BlockGlyph.Full, click = toggle)
        }
    }
    Spacer(Modifier.fillMaxWidth().height(.75.dp).background(palette.outlineVariant))
}

@Composable
internal fun BlockReader(
    title: String,
    close: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    document: Boolean = false,
    body: @Composable ColumnScope.(viewport: Dp) -> Unit,
) {
    if (!LocalPageActive.current) return
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        val dark = LocalDark.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        // Handle selection before dismissing the reader, independently of the underlying chat.
        BackPane(true, close) {
            TranscriptBox(Modifier.fillMaxSize().background(palette.surface).safeDrawingPadding()) {
                BoxWithConstraints(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                    val viewport = maxWidth
                    Column(Modifier.fillMaxSize()) {
                        if (document) {
                            PreviewHeaderLayout(title, close, null, action = {
                                Row(Modifier.horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically, content = actions)
                            }, document = true)
                        } else BlockToolbar(title, true, viewport, close, actions)
                        body(viewport)
                    }
                }
            }
        }
    }
}

// A simple round rect lets HWUI clip the entire scrolling panel without a
// panel-sized path mask. The border also uses Compose's round-rect fast path.
internal val BlockPanelShape: Shape = RoundedCornerShape(17.dp)

// Reuse the panel's existing clip layer while the transcript translates it.
// Keep tiny panels on the direct path. Limit each surface to 2 MiB in RGBA8
// and avoid long, thin textures on oversized displays.
internal fun cacheBlockPixels(width: Float, height: Float): Boolean =
    width in 1f..2048f && height in 1f..2048f && width * height in 90_000f..524_288f

@Composable
internal fun BlockPanel(
    title: String,
    cachePreview: Boolean,
    actions: @Composable RowScope.(full: Boolean) -> Unit,
    body: @Composable ColumnScope.(full: Boolean, open: () -> Unit, viewport: Dp) -> Unit,
) {
    var full by rememberSaveable { mutableStateOf(false) }
    val open = { full = true }
    val context = LocalContext.current
    val cache = cachePreview && !full && remember(context) {
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == false
    }
    // Share one width measurement between the toolbar and the code/table body.
    // It must follow the actual pane, including nested lists and split-screen resizing.
    BoxWithConstraints(
        Modifier.fillMaxWidth().graphicsLayer {
            shape = BlockPanelShape
            clip = true
            // HWUI invalidates this layer on selection, highlighting and content
            // changes. Keep the original text, accessibility and hit targets live.
            compositingStrategy = if (cache && cacheBlockPixels(size.width, size.height))
                CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
            .background(palette.surface)
            .border(1.dp, palette.outlineVariant, BlockPanelShape)
    ) {
        val viewport = maxWidth
        Column(Modifier.fillMaxWidth()) {
            BlockToolbar(title, false, viewport, open) { actions(false) }
            body(false, open, viewport)
        }
    }
    if (full)
        BlockReader(title, { full = false }, actions = { actions(true) }) { viewport ->
            body(true, open, viewport)
        }
}
