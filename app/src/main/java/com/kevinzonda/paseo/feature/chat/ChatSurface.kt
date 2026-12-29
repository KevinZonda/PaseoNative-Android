package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import com.kevinzonda.paseo.design.LocalDark
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.glassBackdrop
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.navigation.LocalChatWidth
import com.kevinzonda.paseo.navigation.LocalComposerWidth
import com.kevinzonda.paseo.navigation.LocalTabletSizing
import com.kevinzonda.paseo.ui.keepPanelStill

// The reverse list needs the new inset in the same measure pass as the sent
// bubble. Feeding the editor height back through onSizeChanged is a frame late.
@Composable
internal fun ChatSurface(
    composer: @Composable (ChatViewport, Modifier) -> Unit,
    content: @Composable BoxScope.(ChatViewport, Dp) -> Unit,
) {
    val readingWidth = (LocalTabletSizing.current?.chatLimit ?: Dp.Infinity) - 36.dp
    val composerWidth = LocalComposerWidth.current
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val viewport = chatViewport(maxHeight)
        SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
            val dock = subcompose("composer") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    composer(viewport, Modifier.widthIn(max = composerWidth).keepPanelStill())
                }
            }.single().measure(constraints.copy(minHeight = 0))
            val inset = viewport.dock(dock.height.toDp())
            val transcript = subcompose("transcript") {
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalChatWidth provides readingWidth) { content(viewport, inset) }
                }
            }.single().measure(constraints)
            layout(transcript.width, transcript.height) {
                transcript.placeRelative(0, 0)
                dock.placeRelative(0, transcript.height - dock.height)
            }
        }
    }
}

@Composable
internal fun ChatSurface(content: @Composable BoxScope.(ChatViewport, Dp, Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val viewport = chatViewport(maxHeight)
        var dockHeight by remember(viewport.singleRow) { mutableIntStateOf(0) }
        val dock = viewport.dock(with(LocalDensity.current) { dockHeight.toDp() })
        val composer = Modifier.align(Alignment.BottomCenter).widthIn(max = LocalComposerWidth.current).keepPanelStill()
            .onSizeChanged { dockHeight = it.height }
        content(viewport, dock, composer)
    }
}

// Capture only the transcript. The edge fades and floating controls draw above it.
@Composable
internal fun BoxScope.ChatTranscript(
    backdrop: CouiBackdrop,
    viewport: ChatViewport,
    dockDp: Dp,
    scrolled: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    val singleRow = viewport.singleRow
    val bg = if (LocalDark.current) palette.background else palette.surface
    Box(
        Modifier.fillMaxSize()
            // The compact keyboard strip and single-row editor are solid. The
            // task dock is clipped away, so no visible control can sample this layer.
            .then(if (singleRow) Modifier else Modifier.glassBackdrop(backdrop, LocalGlassLevel.current))
            .background(bg)
            .then(if (singleRow) Modifier.padding(top = viewport.status, bottom = dockDp)
                .clipToBounds() else Modifier),
        content = content,
    )
    if (singleRow && scrolled) {
        // Fade only the clipped leading edge, leaving the last full line legible.
        val fade = ((viewport.usable - dockDp) / 3).coerceIn(0.dp, 12.dp)
        Box(Modifier.fillMaxWidth().padding(top = viewport.status).height(fade)
            .background(remember(bg) { Brush.verticalGradient(listOf(bg, bg.copy(alpha = 0f))) }))
    }
    if (!singleRow) Box(
        Modifier.fillMaxWidth()
            .height(viewport.header + 3.dp)
            .background(remember(bg) {
                Brush.verticalGradient(
                    0f to bg,
                    .56f to bg,
                    .77f to bg.copy(alpha = .58f),
                    1f to bg.copy(alpha = 0f),
                )
            })
    )
    if (!singleRow) Box(
        Modifier.align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(dockDp + 14.dp)
            .background(remember(bg) {
                Brush.verticalGradient(
                    listOf(bg.copy(alpha = 0f), bg.copy(alpha = .76f), bg, bg)
                )
            })
    )
}

internal fun ChatViewport.transcriptPadding(bottom: Dp, topOffset: Dp = 0.dp) =
    if (singleRow) PaddingValues(18.dp, 2.dp, 18.dp, 5.dp)
    else PaddingValues(18.dp, header - topOffset, 18.dp, bottom + 12.dp)

internal fun Modifier.messageArrival(enter: Animatable<Float, AnimationVector1D>?) =
    if (enter == null) this else graphicsLayer {
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = .3f + .7f * enter.value
        translationY = (1f - enter.value) * 7.dp.toPx()
    }
