package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.canRenderGlass
import kotlin.math.ceil

internal class ChatBands(
    val header: CouiBackdrop?,
    val body: Modifier,
    val top: Modifier?,
    val bottom: Modifier,
)

// The editor, jump button and task row share the bottom source. The island
// needs a different source because COUI maps each reader to its source bounds.
@Composable
internal fun rememberChatBands(
    backdrop: CouiBackdrop,
    viewport: ChatViewport,
    dock: Dp,
    tasks: Dp,
    islandVisible: Boolean = true,
): ChatBands? {
    if (viewport.singleRow || !canRenderGlass(LocalGlassLevel.current)) return null
    // Leave a blur gutter beyond the controls. Round the animated editor height
    // up in steps so changing one line doesn't resize a texture on every frame.
    val top = if (islandVisible) viewport.header + 64.dp else 0.dp
    val extent = dock + maxOf(64.dp, tasks + 12.dp) + 64.dp
    val bottom = 32.dp * ceil(extent / 32.dp)
    // In a short window or with the editor expanded, a single source is cheaper.
    if (top + bottom > viewport.height * .75f) return null

    val header = if (islandVisible) rememberCouiBackdrop() else null
    val layer = rememberGraphicsLayer()
    return remember(backdrop, header, layer, top, bottom) {
        // Record the real, interactive transcript once. Replay three disjoint
        // integer-aligned regions so translucent content is never drawn twice.
        val body = Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            clipRect(top = top.roundToPx().toFloat(), bottom = size.height - bottom.roundToPx()) {
                drawLayer(layer)
            }
        }
        val upper = header?.let {
            Modifier.fillMaxWidth().height(top).couiBackdrop(it).drawBehind { drawLayer(layer) }
        }
        val lower = Modifier.fillMaxWidth().height(bottom).couiBackdrop(backdrop).drawBehind {
            translate(top = size.height - layer.size.height) { drawLayer(layer) }
        }
        ChatBands(header, body, upper, lower)
    }
}
