package com.kevinzonda.paseo

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
private fun RichButton(text: String, click: () -> Unit) {
    BasicText(
        text,
        Modifier.clip(CouiShape(20.dp)).clickable(onClick = click).padding(14.dp, 12.dp),
        style = TextStyle(color = accent, fontSize = 15.sp, fontWeight = FontWeight.Medium),
    )
}

@Composable
private fun RichLinkedFile(m: PaseoModel, link: RichLink) {
    val target = link.target
    var failure by remember { mutableStateOf<Exception?>(null) }
    val download = {
        m.rich.link = null
        m.downloadLink(link)
    }
    var content by remember { mutableStateOf<List<String>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val socket = m.daemon
    val refused = m.rich.refused
    LaunchedEffect(revision, socket, refused) {
        failure = null
        content = null
        try {
            val file = loadRichResource(m, target, allowExternal = true, maxBytes = FILE_PREVIEW_LIMIT)
            content = withContext(Dispatchers.Default) { richTextLines(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(
                target.path.substringAfterLast('/'),
                style = TextStyle(color = ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val origin = if (socket == null) ui("离线缓存") else if (target.outside) ui("工作区外") else ui("工作区")
            BasicText(
                origin + " · " + target.path,
                style = TextStyle(color = muted, fontSize = 12.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (socket != null && !refused && failure == null)
            Action(I.Download, ui("下载文件"), click = download)
        RichButton(ui("关闭")) { m.rich.link = null }
    }
    failure?.let { problem ->
        BasicText(
            problem.message ?: ui("无法预览文件"),
            Modifier.padding(vertical = 14.dp),
            style = TextStyle(color = muted, fontSize = 15.sp),
        )
        Row {
            if (problem !is PreviewTooLarge) RichButton(ui("重试")) { revision++ }
            if (socket != null && !refused) RichButton(ui("下载文件"), download)
        }
        return
    }
    val lines = content
    if (lines == null) {
        BasicText(
            ui("正在读取文件…"),
            Modifier.padding(vertical = 18.dp),
            style = TextStyle(color = muted, fontSize = 14.sp),
        )
        return
    }
    val size = minOf(lines.size, LINE_LIMIT)
    val first = target.lineStart ?: 0
    val last = target.lineEnd ?: first
    if (lines.size > size || last > size) {
        BasicText(
            if (last > size) ui("目标行超出当前预览范围") else ui("仅显示前 100,000 行"),
            style = TextStyle(color = muted, fontSize = 13.sp),
        )
    }
    val state =
        rememberLazyListState(
            initialFirstVisibleItemIndex = if (first in 1..size) (first - 3).coerceAtLeast(0) else 0
        )
    SelectionContainer {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.8f).padding(top = 12.dp), state = state) {
            items(size) { i ->
                val highlight = i + 1 in first..last
                val bg = if (highlight) accent.copy(alpha = .17f) else Color.Transparent
                Row(
                    Modifier.fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    BasicText(
                        (i + 1).toString(),
                        Modifier.width(48.dp),
                        style =
                            TextStyle(
                                color = if (highlight) accent else muted,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                    )
                    BasicText(
                        lines[i],
                        Modifier.weight(1f),
                        style =
                            TextStyle(
                                color = ink,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 19.sp,
                            ),
                    )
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
    val dismiss = { m.rich.link = null }
    key(link) {
        val canDownload = !target.external && !target.path.startsWith("data:", true) &&
            m.daemon != null && !m.rich.refused
        var approved by remember {
            mutableStateOf(!target.outside && !target.external && (!canDownload || target.lineStart != null))
        }
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                Modifier.safeDrawingPadding()
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .padding(12.dp)
                    .background(palette.surface, CouiShape(26.dp))
                    .padding(16.dp)
            ) {
                if (!approved) {
                    val title = when {
                        target.external -> ui("打开外部链接？")
                        target.outside -> ui("读取工作区外的文件？")
                        else -> ui("查看文件")
                    }
                    val origin =
                        if (target.external) target.path.toHttpUrl().host
                        else ui("主机 · ") + m.active?.name.orEmpty()
                    BasicText(
                        title,
                        style =
                            TextStyle(
                                color = ink,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                    BasicText(
                        origin,
                        Modifier.padding(vertical = 10.dp),
                        style = TextStyle(color = ink, fontSize = 15.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SelectionContainer {
                        BasicText(
                            target.path,
                            Modifier.heightIn(max = 170.dp).verticalScroll(rememberScrollState()),
                            style = TextStyle(color = muted, fontSize = 14.sp, lineHeight = 20.sp),
                        )
                    }
                    FlowRow(Modifier.align(Alignment.End).padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                        RichButton(ui("取消"), dismiss)
                        if (canDownload) RichButton(ui("下载文件")) {
                            dismiss()
                            m.downloadLink(link)
                        }
                        RichButton(if (target.external) ui("打开") else ui("预览")) {
                            if (!link.matches(m)) dismiss()
                            else if (target.external) {
                                dismiss()
                                val intent =
                                    Intent(Intent.ACTION_VIEW, target.path.toUri())
                                        .addCategory(Intent.CATEGORY_BROWSABLE)
                                runCatching { context.startActivity(intent) }
                                    .onFailure { m.error = ui("没有可用的浏览器") }
                            } else approved = true
                        }
                    }
                } else RichLinkedFile(m, link)
            }
        }
    }
}
