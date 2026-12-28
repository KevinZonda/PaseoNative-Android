package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.mediaDownload
import com.kevinzonda.paseo.ui
import java.net.URI
import kotlinx.coroutines.CancellationException

internal const val RICH_MEDIA_LIMIT = 16 * 1024 * 1024

// Retain only an opaque ID here. An active row owns all bytes, codec handles and callbacks.
private var activePreview by mutableStateOf<Any?>(null)

internal fun richMediaOrigin(target: RichTarget): String =
    when {
        target.external ->
            runCatching { URI(target.raw).host }.getOrNull()?.let { ui("外部链接 {0}", it) } ?: ui("外部链接")
        target.outside -> ui("工作区外 {0}", target.path.substringBefore('?'))
        else -> ui("主机文件")
    }

@Composable
internal fun RichMedia(
    m: PaseoModel,
    target: RichTarget,
    label: String,
    showDownload: Boolean = true,
) {
    val (name, icon) =
        when (target.kind) {
            RichKind.VIDEO -> ui("视频") to I.Movie
            RichKind.AUDIO -> ui("音频") to I.GraphicEq
            RichKind.PDF -> "PDF" to I.PictureAsPdf
            else -> return
        }
    key(m.active?.uid, m.agentId, m.workspaceId, m.page, target) {
        val token = remember { Any() }
        val open = activePreview === token
        fun close() {
            if (activePreview === token) activePreview = null
        }
        val shape = CouiShape(20.dp)
        val fileName =
            target.path
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('/')
                .substringAfterLast('\\')
        val title = label.ifBlank { fileName.ifBlank { name } }.take(180)
        val source = remember(target) { richMediaOrigin(target) }
        Column(
            Modifier.fillMaxWidth()
                .padding(vertical = 5.dp)
                .clip(shape)
                .background(muted.copy(alpha = .065f))
                .border(1.dp, muted.copy(alpha = .14f), shape)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .then(if (open) Modifier else Modifier.tactile { activePreview = token })
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(40.dp).background(accent.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(icon, name, Modifier.size(22.dp), colorFilter = ColorFilter.tint(accent))
                }
                Column(Modifier.weight(1f)) {
                    MediaText(title, strong = true)
                    MediaText(
                        if (open) ui("{0}（{1}）", name, source) else ui("点击加载{0}（{1}）", name, source),
                        color = muted,
                        lines = 2,
                    )
                }
                if (showDownload && !target.external && m.daemon != null)
                    Action(I.Download, ui("下载文件"), click = mediaDownload(m, target))
                if (open) Action(I.Close, ui("关闭预览")) { close() }
                else if (target.external) Icon(I.ChevronRight, ui("预览"), Modifier.size(24.dp), muted)
            }
            if (open) {
                DisposableEffect(token) { onDispose { close() } }
                // Keep the user's explicit load and position. Readers suspend their native
                // resources on stop without repeating the external request on return.
                LoadedMedia(m, target, title)
            }
        }
    }
}

@Composable
internal fun CloseInlineMedia() {
    LaunchedEffect(Unit) { activePreview = null }
}

// The file dialog has already obtained permission to load this particular target.
@Composable
internal fun MediaContent(
    m: PaseoModel,
    target: RichTarget,
    title: String,
    initialData: RichData? = null,
) {
    if (target.kind !in setOf(RichKind.AUDIO, RichKind.VIDEO, RichKind.PDF)) return
    CloseInlineMedia()
    key(m.active?.uid, m.agentId, m.workspaceId, target, initialData?.bytes) {
        LoadedMedia(m, target, title, initialData)
    }
}

@Composable
private fun LoadedMedia(
    m: PaseoModel,
    target: RichTarget,
    title: String,
    initialData: RichData? = null,
) {
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        var bytes by remember { mutableStateOf<ByteArray?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var oversized by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                val data = initialData?.takeIf { attempt == 0 } ?:
                    loadRichResource(
                        m,
                        target,
                        allowExternal = target.external || target.outside,
                        maxBytes = RICH_MEDIA_LIMIT,
                    )
                require(data.bytes.isNotEmpty()) { ui("文件为空") }
                if (data.bytes.size > RICH_MEDIA_LIMIT) throw tooLarge(RICH_MEDIA_LIMIT)
                bytes = data.bytes
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                oversized = e.exceedsPreviewLimit
                error = e.message?.takeIf { it.isNotBlank() }?.take(160) ?: ui("加载失败")
            }
        }
        val content = bytes
        when {
            error != null ->
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MediaText(error.orEmpty(), Modifier.weight(1f), color = muted, lines = 3)
                    if (!oversized) Action(I.Refresh, ui("重试")) { attempt++ }
                    else if (target.external)
                        LinkButton({ openRichLink(m, target) }) { Text(ui("在浏览器中打开")) }
                }
            content == null ->
                Row(
                    Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                    MediaText(ui("正在加载到内存…"), color = muted)
                }
            target.kind == RichKind.PDF -> RichMediaPdf(content, title) { error = it }
            else -> RichMediaPlayer(content, title, target.kind == RichKind.VIDEO) { error = it }
        }
    }
}

@Composable
internal fun MediaText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = ink,
    strong: Boolean = false,
    lines: Int = 1,
) {
    BasicText(
        text,
        modifier,
        TextStyle(
            color = color,
            fontSize = if (strong) 15.sp else 13.sp,
            lineHeight = if (strong) 22.sp else 19.sp,
            fontWeight = if (strong) FontWeight.Medium else FontWeight.Normal,
        ),
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
    )
}

// Ownership stays above this switch. Changing presentation never recreates the decoder.
@Composable
internal fun MediaViewport(
    title: String,
    fullscreen: Boolean,
    setFullscreen: (Boolean) -> Unit,
    video: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Keep the chat row at its previous height so a LazyColumn doesn't recycle its
    // owner while the preview is in a separate window.
    var inlineHeight by remember { mutableIntStateOf(0) }
    if (fullscreen) {
        Spacer(Modifier.height(with(LocalDensity.current) { inlineHeight.toDp() }))
        if (video) {
            MediaPreviewDialog({ setFullscreen(false) }) {
                Column(Modifier.fillMaxSize().safeDrawingPadding(), content = content)
            }
            return
        }
        Dialog(
            onDismissRequest = { setFullscreen(false) },
            properties =
                DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Column(
                Modifier.fillMaxSize()
                    .background(palette.surface)
                    .safeDrawingPadding()
            ) {
                Row(
                    Modifier.padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MediaText(title, Modifier.weight(1f), strong = true)
                    Action(I.FullscreenExit, ui("退出全屏")) { setFullscreen(false) }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    content = content,
                )
            }
        }
    } else
        Column(
            Modifier.fillMaxWidth().onSizeChanged { inlineHeight = it.height },
            content = content,
        )
}
