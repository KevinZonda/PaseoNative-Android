package com.kevinzonda.paseo.design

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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop

internal class DockBackdrop(val body: Modifier, val strip: Modifier? = null)

// Include vertical padding, press/drag travel and the FAB's optical bounds.
internal val DockCaptureMargin = 96.dp

// Only the bottom dock samples the sidebar or gallery. Keep one display list for the
// whole pane, but force an offscreen texture only for the dock and its margins.
// The real list retains its original measurement, hit targets and semantics.
@Composable
internal fun rememberDockBackdrop(
    source: CouiBackdrop,
    enabled: Boolean,
    viewportHeightPx: Int,
    dockSize: Dp,
): DockBackdrop {
    if (!enabled) return DockBackdrop(Modifier)
    val height = dockSize + DockCaptureMargin
    val top = viewportHeightPx - with(LocalDensity.current) { height.roundToPx() }
    if (top <= 0) return DockBackdrop(Modifier.couiBackdrop(source))

    val layer = rememberGraphicsLayer()
    return remember(source, layer, height, top) {
        // Both clips share an integer edge. Draw every pixel once, including
        // translucent rows during entrance and removal animations.
        val body = Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            clipRect(bottom = top.toFloat()) { drawLayer(layer) }
        }
        val strip = Modifier.fillMaxWidth().height(height).couiBackdrop(source).drawBehind {
            translate(top = -top.toFloat()) { drawLayer(layer) }
        }
        DockBackdrop(body, strip)
    }
}
