package com.kevinzonda.paseo

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.shape.CouiShape
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val LINE_LIMIT = 100_000

internal fun richTextLines(file: RichData): List<String> {
    if (file.bytes.any { it == 0.toByte() }) throw IOException(ui("此文件不是文本"))
    val text =
        try {
            file.bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IOException(ui("仅支持 UTF-8 文本"))
        }
    return text
        .lineSequence()
        .take(LINE_LIMIT + 1)
        .map {
            if (it.length > 8192) it.take(8192) + ui("…（本行已截断）") else it
        }
        .toList()
}

@Composable
private fun LinkedImage(m: PaseoModel, target: RichTarget, title: String, initialData: RichData?) {
    // RichLinkHost has already confirmed the exact file. Share one tile with the zoom viewer.
    val tile = remember(target) { ImageTile(target, title).apply { request() } }
    DisposableEffect(tile) { onDispose { tile.release() } }
    tile.Fetch(m, initialData)
    var fullscreen by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().heightIn(max = 440.dp).aspectRatio(1f)
            .clip(CouiShape(16.dp)).background(ink.copy(alpha = .06f)),
        contentAlignment = Alignment.Center,
    ) {
        RichImageContent(
            tile,
            full = false,
            modifier = Modifier.fillMaxSize().clickable(
                role = Role.Button,
                onClickLabel = ui("全屏查看图片"),
            ) { fullscreen = true },
        )
    }
    if (fullscreen) RichImageViewer(m, listOf(tile), 0) { fullscreen = false }
}

@Composable
private fun RichLinkedFile(m: PaseoModel, link: RichLink, download: (() -> Unit)?) {
    val target = link.target
    val title = if (target.path.startsWith("data:", true)) ui("图片") else target.path.substringAfterLast('/')
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!target.path.startsWith("data:", true)) {
                val origin = when {
                    m.daemon == null -> ui("离线缓存")
                    target.outside -> ui("工作区外")
                    else -> ui("工作区")
                }
                Text(origin + " · " + target.path, color = muted, fontSize = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (download != null) Action(I.Download, ui("下载文件"), click = download)
        Action(I.Close, ui("关闭")) { m.rich.link = null }
    }
    Spacer(Modifier.height(12.dp))
    var failure by remember { mutableStateOf<Exception?>(null) }
    var content by remember { mutableStateOf<List<String>?>(null) }
    var binary by remember { mutableStateOf<RichData?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val preview = binary?.let { target.withPreviewType(it.mime) } ?: target
    when (preview.kind) {
        RichKind.IMAGE -> LinkedImage(m, preview, title, binary)
        RichKind.AUDIO, RichKind.VIDEO, RichKind.PDF ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                MediaContent(m, preview, title, initialData = binary)
            }
        RichKind.FILE -> {
            LaunchedEffect(revision) {
                failure = null
                try {
                    val data = loadRichResource(m, target, allowExternal = true, maxBytes = FILE_PREVIEW_LIMIT)
                    // Extensionless files can acquire their type from the daemon's binary frame.
                    if (target.withPreviewType(data.mime).kind == RichKind.FILE)
                        content = withContext(Dispatchers.Default) { richTextLines(data) }
                    else binary = data
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
            val problem = failure
            val lines = content
            when {
                problem != null -> {
                    Hint(problem.message ?: ui("无法预览文件"), Modifier.padding(vertical = 14.dp))
                    Row {
                        if (problem !is PreviewTooLarge)
                            LinkButton({ revision++ }) { Text(ui("重试")) }
                        if (download != null) LinkButton(download) { Text(ui("下载文件")) }
                    }
                }
                lines == null -> Hint(ui("正在读取文件…"), Modifier.padding(vertical = 18.dp))
                else -> {
                    val size = minOf(lines.size, LINE_LIMIT)
                    val first = target.lineStart ?: 0
                    val last = target.lineEnd ?: first
                    if (lines.size > size || last > size)
                        Hint(if (last > size) ui("目标行超出当前预览范围") else ui("仅显示前 100,000 行"))
                    val state = rememberFilePosition(m, target.path, first, size)
                    FileTextReader(state, size, Modifier.fillMaxWidth().fillMaxHeight(.8f),
                        highlight = first..last) { lines[it] }
                }
            }
        }
        RichKind.WEB, RichKind.BLOCKED -> return
    }
}

/** One overlay per model, above navigation. Keeps chat and subagent scroll positions intact. */
@Composable
internal fun RichLinkHost(m: PaseoModel) {
    val link = m.rich.link ?: return
    if (!link.matches(m)) {
        LaunchedEffect(link) { if (m.rich.link === link) m.rich.link = null }
        return
    }
    val target = link.target
    val context = LocalContext.current
    val dismiss = { if (m.rich.link === link) m.rich.link = null }
    key(link) {
        val canDownload = !target.external && !target.path.startsWith("data:", true) &&
            m.daemon != null && !m.rich.refused
        val download: (() -> Unit)? = if (canDownload) {
            {
                dismiss()
                m.downloadLink(link)
            }
        } else null
        var approved by remember {
            mutableStateOf(!target.outside && !target.external && (!canDownload || target.lineStart != null))
        }
        if (!approved) {
            val title = when {
                target.external -> ui("打开外部链接？")
                target.outside -> ui("读取工作区外的文件？")
                else -> ui("查看文件")
            }
            val origin = if (target.external) target.path.toHttpUrl().host
                else ui("主机 · ") + m.active?.name.orEmpty()
            com.itos.coui.dialog.Dialog(
                onDismissRequest = dismiss,
                title = title,
                dismissAction = CouiDialogAction(ui("取消"), dismiss),
                neutralAction = download?.let { CouiDialogAction(ui("下载文件"), it) },
                confirmAction = CouiDialogAction(
                    if (target.external) ui("打开") else ui("预览"),
                    {
                        if (!link.matches(m)) dismiss()
                        else if (target.external) {
                            dismiss()
                            val intent = Intent(Intent.ACTION_VIEW, target.path.toUri())
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                            runCatching { context.startActivity(intent) }
                                .onFailure { m.error = ui("没有可用的浏览器") }
                        } else approved = true
                    },
                    style = CouiButtonStyle.Primary,
                    colors = actionColors(),
                ),
            ) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                        Text(origin, color = ink, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                        Text(target.path, Modifier.padding(top = 6.dp), color = muted, fontSize = 14.sp,
                            lineHeight = 20.sp)
                    }
                }
            }
        } else {
            Dialog(
                onDismissRequest = dismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Column(
                    Modifier.safeDrawingPadding().widthIn(max = 720.dp).fillMaxWidth().padding(12.dp)
                        .clip(CouiShape(26.dp)).background(palette.surface).padding(16.dp)
                ) {
                    key(m.daemon, m.rich.refused) { RichLinkedFile(m, link, download) }
                }
            }
        }
    }
}
