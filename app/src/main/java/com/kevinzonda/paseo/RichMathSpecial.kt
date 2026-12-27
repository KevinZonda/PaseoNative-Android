package com.kevinzonda.paseo

import android.content.ClipData
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.itos.coui.shape.CouiShape
import kotlinx.coroutines.launch

@Composable
private fun SpecialAction(label: String, click: () -> Unit) {
    Box(Modifier.clip(CouiShape(22.dp)).clickable(onClick = click)
        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp).padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center) {
        BasicText(label, style = TextStyle(color = accent, fontSize = 13.sp, fontWeight = FontWeight.Medium))
    }
}

@Composable
internal fun RichSourceText(source: String, size: Float) {
    SelectionContainer {
        BasicText(
            if (source.length <= 8192) source else source.take(8192) + "…",
            style = TextStyle(color = ink, fontSize = (size * .9f).sp, lineHeight = (size * 1.36f).sp,
                fontFamily = FontFamily.Monospace),
            maxLines = 14, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun RichSpecial(source: String, language: String, size: Float, streaming: Boolean) {
    val html = language == "html"
    val diagram = language == "mermaid"
    val formula = language == "math" || language == "latex"
    val title = when { html -> "HTML"; diagram -> "Mermaid"; else -> "LaTeX" }
    var preview by remember(source, language) { mutableStateOf(false) }
    val canPreview = !streaming && if (html) source.length <= 65_536 else diagram && richDiagramAllowed(source)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().clip(CouiShape(18.dp)).background(ink.copy(alpha = .046f))
        .padding(horizontal = 14.dp).padding(bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, Modifier.weight(1f), style = TextStyle(color = muted, fontSize = 13.sp))
            if (canPreview) SpecialAction(if (html) ui("静态预览") else ui("查看图表")) { preview = true }
            if (source.length <= 96_000) SpecialAction(ui("复制源码")) {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, source))) }
            }
        }
        if (formula && !streaming) RichFormulaBlock(source, size)
        else RichSourceText(source, size)
        if (!streaming && (html || diagram) && !canPreview) {
            BasicText(ui("内容过大或包含不支持的指令，仅显示源码"), Modifier.padding(top = 8.dp),
                style = TextStyle(color = muted, fontSize = 12.sp))
        }
    }
    if (canPreview && preview) {
        Dialog({ preview = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(if (LocalDark.current) Color(0xff1c1b1a) else Color.White)
                .safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(if (html) ui("HTML · 静态文本") else ui("Mermaid · 双指缩放"), Modifier.weight(1f),
                        style = TextStyle(color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium))
                    SpecialAction(ui("关闭")) { preview = false }
                }
                if (html) RichStaticPreview(source, size) else RichDiagramPreview(source)
            }
        }
    }
}
