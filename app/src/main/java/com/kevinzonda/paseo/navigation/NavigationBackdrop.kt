package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.BoxWithConstraintsScope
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

internal class NavigationBackdrop(val body: Modifier, val strip: Modifier? = null)

// Only the bottom dock samples the session list. Keep one display list for the
// whole pane, but force an offscreen texture only for the dock and its margins.
// The real list retains its original measurement, hit targets and semantics.
@Composable
internal fun BoxWithConstraintsScope.navigationBackdrop(
    source: CouiBackdrop,
    enabled: Boolean,
    split: Boolean,
    dockSize: Dp,
): NavigationBackdrop {
    if (!enabled) return NavigationBackdrop(Modifier)
    // Include vertical padding, press/drag travel and the FAB's optical bounds.
    val height = dockSize + 96.dp
    val top = constraints.maxHeight - with(LocalDensity.current) { height.roundToPx() }
    if (!split || top <= 0) return NavigationBackdrop(Modifier.couiBackdrop(source))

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
        NavigationBackdrop(body, strip)
    }
}
