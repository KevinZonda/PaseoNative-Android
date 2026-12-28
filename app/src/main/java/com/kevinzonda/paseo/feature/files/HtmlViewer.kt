package com.kevinzonda.paseo.feature.files

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.itos.coui.segmentbutton.SegmentedControl
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.*
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

@Composable
private fun HtmlSurface(text: String, modifier: Modifier) {
    var failed by remember(text) { mutableStateOf(false) }
    if (!LocalPageActive.current) return
    if (failed) {
        Column(modifier) {
            Hint(ui("无法渲染网页，可切换到源码"), Modifier.padding(12.dp))
            if (text.length <= 65_536) RichStaticPreview(text, 16f)
        }
        return
    }
    key(text) {
        AndroidView(
            factory = { context -> htmlWebView(context, text) { failed = true } },
            modifier = modifier,
            onRelease = { it.destroy() },
        )
    }
}

@Composable
internal fun HtmlSource(text: String) {
    val lines = remember(text) { BlockLines(text, splitLong = true) }
    FileTextReader(
        rememberLazyListState(), lines.count, Modifier.fillMaxSize(),
        lineNumber = lines::lineNumber, line = lines::text,
    )
}

@Composable
internal fun HtmlViewer(
    text: String,
    title: String,
    modifier: Modifier = Modifier.fillMaxSize(),
    initialSource: Boolean = false,
    allowFull: Boolean = true,
    refresh: () -> Unit = {},
    sourceContent: @Composable () -> Unit = { HtmlSource(text) },
) {
    var source by rememberSaveable { mutableStateOf(initialSource) }
    var full by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val restart = {
        reload++
        refresh()
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SegmentedControl(
                modifier = Modifier.weight(1f).padding(end = 4.dp),
                labels = listOf(ui("预览"), ui("源码")),
                selectedIndex = if (source) 1 else 0,
                onSelected = { source = it == 1 },
                commitOnRelease = true,
                containerColor = palette.surfaceVariant,
                indicatorColor = if (LocalDark.current) palette.outlineVariant else palette.surface,
            )
            Action(I.Refresh, ui("刷新"), click = restart)
            if (allowFull)
                Action(I.Fullscreen, ui("全屏预览")) { full = true }
        }
        if (full) {
            BlockReader(title, close = { full = false }, actions = {
                Action(I.Refresh, ui("刷新"), click = restart)
            }) {
                if (source) HtmlSource(text)
                else key(reload) { HtmlSurface(text, Modifier.fillMaxSize()) }
            }
        } else if (source) sourceContent()
        else key(reload) {
            HtmlSurface(text, Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)))
        }
    }
}

@Composable
internal fun ChatHtmlReader(source: String, close: () -> Unit) {
    val copy = rememberBlockCopy(source)
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) scope.launch {
            failed = false
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(source) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    BlockReader(ui("HTML 预览"), close, actions = {
        BlockButton(BlockGlyph.Copy) { copy(BlockCopyFormat.Markdown) }
        Action(I.Download, ui("下载文件")) { save.launch("preview.html") }
    }) {
        if (failed) Hint(ui("保存失败"))
        HtmlViewer(source, "HTML", allowFull = false)
    }
}
