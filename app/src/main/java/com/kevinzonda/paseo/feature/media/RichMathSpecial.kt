package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.muted
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.files.ChatHtmlReader
import com.kevinzonda.paseo.feature.files.htmlFits
import com.kevinzonda.paseo.ui

@Composable
internal fun RichSourceText(source: String, size: Float) {
    TranscriptSelection {
        BasicText(
            if (source.length <= 8192) source else source.take(8192).trimEnd { it.isHighSurrogate() } + "…",
            style = TextStyle(color = ink, fontSize = (size * .9f).sp, lineHeight = (size * 1.36f).sp,
                fontFamily = FontFamily.Monospace),
            maxLines = 14, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun RichSpecial(source: String, language: String, size: Float, streaming: Boolean) {
    val html = language == "html" || language == "htm"
    val diagram = language == "mermaid"
    val formula = language == "math" || language == "latex"
    val title = when { html -> "HTML"; diagram -> "Mermaid"; else -> "LaTeX" }
    var preview by rememberSaveable(source, language) { mutableStateOf(false) }
    val canPreview = remember(source, streaming, html, diagram) {
        !streaming && if (html) htmlFits(source) else diagram && richDiagramAllowed(source)
    }
    // Full screen always has a plain source view, including unsupported diagrams and long HTML.
    RichCodeBlock(source, "", streaming, size, title = title, initialWrap = true) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (formula && !streaming) RichFormulaBlock(source, size)
            else RichSourceText(source, size)
        }
        if (canPreview)
            BlockFooter(if (html) ui("HTML 预览") else ui("查看图表")) { preview = true }
        else if (!streaming && (html || diagram))
            BasicText(
                ui("内容过大或包含不支持的指令，仅显示源码"),
                Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                style = TextStyle(color = muted, fontSize = 12.sp),
            )
    }
    if (canPreview && preview) {
        if (html) {
            ChatHtmlReader(source) { preview = false }
            return
        }
        val copy = rememberBlockCopy(source)
        BlockReader(
            ui("Mermaid（双指缩放）"),
            close = { preview = false },
            actions = { BlockButton(BlockGlyph.Copy) { copy(BlockCopyFormat.Markdown) } },
        ) {
            RichDiagramPreview(source)
        }
    }
}
