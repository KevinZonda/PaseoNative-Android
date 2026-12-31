package com.kevinzonda.paseo.feature.media

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.shape.CouiShape
import com.itos.coui.theme.LocalCouiTextStyle
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.downloadSize
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.*
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val LINE_LIMIT = 100_000

internal fun richFileText(file: RichData): String {
    if (file.bytes.any { it == 0.toByte() }) throw IOException(ui("此文件不是文本"))
    val text =
        try {
            file.bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IOException(ui("仅支持 UTF-8 文本"))
        }
    return text
}

internal fun richTextLines(file: RichData): List<String> = richTextLines(richFileText(file))

private fun richTextLines(text: String): List<String> =
    text.lineSequence()
        .take(LINE_LIMIT + 1)
        .map {
            if (it.length > 8192) it.take(8192) + ui("…（本行已截断）") else it
        }
        .toList()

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
                Text(origin + "  " + target.path, color = muted, fontSize = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (download != null) Action(I.Download, ui("下载文件"), click = download)
        Action(I.Close, ui("关闭")) { m.rich.link = null }
    }
    Spacer(Modifier.height(12.dp))
    var failure by remember { mutableStateOf<Exception?>(null) }
    var content by remember { mutableStateOf<List<String>?>(null) }
    var document by remember { mutableStateOf<String?>(null) }
    var markdown by remember { mutableStateOf(false) }
    var binary by remember { mutableStateOf<RichData?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val preview = binary?.let { target.withPreviewType(it.mime) } ?: target
    when (preview.kind) {
        RichKind.IMAGE -> FileImagePreview(
            m, preview, title, Modifier.fillMaxWidth().heightIn(max = 440.dp).aspectRatio(1f),
            initialData = binary, confirmed = true,
        )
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
                    if (target.withPreviewType(data.mime).kind == RichKind.FILE) {
                        val md = isMarkdownDocument(target.path, data.mime) || isMarkdownDocument(data.name)
                        val render = md || target.htmlAttachment || isHtmlDocument(target.path, data.mime) ||
                            isHtmlDocument(data.name)
                        val raw = withContext(Dispatchers.Default) { richFileText(data) }
                        content = if (!render || target.lineStart != null)
                            withContext(Dispatchers.Default) { richTextLines(raw) } else null
                        markdown = md
                        document = raw.takeIf { render }
                    } else binary = data
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
            val problem = failure
            val lines = content
            val rendered = document
            if (rendered != null && !target.outside)
                WatchHtmlFile(m.daemon, link.cwd, target.path) { revision++ }
            when {
                problem != null -> {
                    Hint(problem.message ?: ui("无法预览文件"), Modifier.padding(vertical = 14.dp))
                    Row {
                        if (!problem.exceedsPreviewLimit)
                            LinkButton({ revision++ }) { Text(ui("重试")) }
                        if (download != null) LinkButton(download) { Text(ui("下载文件")) }
                    }
                }
                rendered != null -> DocumentViewer(
                    rendered, title,
                    state = rememberDocumentPreview(m, target.path, initialSource = target.lineStart != null, linked = true),
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(.82f),
                    previewContent = if (markdown) ({ MarkdownFilePreview(m, target.path, rendered) }) else null,
                    refresh = { revision++ },
                    sourceContent = if (lines != null) ({ LinkedSource(m, target, lines, Modifier.fillMaxSize()) }) else null,
                )
                lines == null -> Hint(ui("正在读取文件…"), Modifier.padding(vertical = 18.dp))
                else -> LinkedSource(m, target, lines, Modifier.fillMaxWidth().fillMaxHeight(.8f))
            }
        }
        RichKind.WEB, RichKind.BLOCKED -> return
    }
}

@Composable
private fun LinkedSource(m: PaseoModel, target: RichTarget, lines: List<String>, modifier: Modifier) {
    val size = minOf(lines.size, LINE_LIMIT)
    val first = target.lineStart ?: 0
    val last = target.lineEnd ?: first
    if (lines.size > size || last > size)
        Hint(if (last > size) ui("目标行超出当前预览范围") else ui("仅显示前 100,000 行"))
    val state = rememberFilePosition(m, target.path, first, size)
    FileTextReader(state, size, modifier,
        highlight = first..last) { lines[it] }
}

@Composable
private fun DownloadPrompt(m: PaseoModel, link: RichLink, dismiss: () -> Unit, download: () -> Unit) {
    val socket = m.daemon
    val target = link.target
    val path = target.path
    val parent = path.substringBeforeLast('/', ".")
    var size by remember(socket, link) { mutableStateOf<Long?>(null) }
    LaunchedEffect(socket, link) {
        if (socket == null || !link.matches(m) || m.rich.refused) return@LaunchedEffect
        try {
            // Never list outside the workspace, even if the host permits the download.
            if (!target.outside && socket.host.uid == link.uid && link.cwd.isNotBlank())
                size = socket.downloadSize(link.cwd, path)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A host may allow the file download but not directory listings.
        }
    }
    com.itos.coui.dialog.Dialog(
        onDismissRequest = dismiss,
        title = if (target.outside) ui("下载工作区外的文件？") else ui("下载文件？"),
        confirmAction = CouiDialogAction(
            ui("下载"), download, style = CouiButtonStyle.Primary, colors = actionColors(),
        ),
        dismissAction = CouiDialogAction(ui("取消"), dismiss),
    ) {
        SelectionContainer {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                    .heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().background(palette.surfaceVariant, CouiShape(16.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(I.Download, null, Modifier.size(24.dp), tint = accent)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BasicText(
                            path.substringAfterLast('/'),
                            style = LocalCouiTextStyle.current.copy(
                                color = ink, fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp, lineHeight = 21.sp, lineBreak = LineBreak.Heading,
                            ),
                        )
                        Text(listOfNotNull(size?.let(::sizeLabel), ui("将保存到下载目录")).joinToString("  "),
                            color = muted, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text(ui("主机 ") + m.active?.name.orEmpty(), color = muted, fontSize = 13.sp)
                    if (parent != ".") Text("$parent/", color = muted, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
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
        val action = target.linkAction()
        var approved by remember { mutableStateOf(action == LinkAction.Preview) }
        if (action == LinkAction.Download) {
            if (download != null) DownloadPrompt(m, link, dismiss, download)
            else LaunchedEffect(link) {
                dismiss()
                m.error = ui("请先连接并授权当前主机")
            }
        } else if (!approved) {
            val title = if (target.external) ui("打开外部链接？") else ui("读取工作区外的文件？")
            val origin = if (target.external) target.path.toHttpUrl().host
                else ui("主机 ") + m.active?.name.orEmpty()
            com.itos.coui.dialog.Dialog(
                onDismissRequest = dismiss,
                title = title,
                dismissAction = CouiDialogAction(ui("取消"), dismiss),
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
                    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)
                        .heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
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
