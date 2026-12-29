package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.SubcomposeLayout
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
import kotlin.math.floor

private const val HeaderOpaqueEnd = .56f
private const val DockOpaqueStart = 2f / 3f

// The reverse list needs the new inset in the same measure pass as the sent
// bubble. Feeding the editor height back through onSizeChanged is a frame late.
@Composable
internal fun ChatSurface(
    composer: @Composable (ChatViewport, Modifier) -> Unit,
    content: @Composable BoxScope.(ChatViewport, Dp) -> Unit,
) {
    val readingWidth = (LocalTabletSizing.current?.chatLimit ?: Dp.Infinity) - 36.dp
    val composerWidth = LocalComposerWidth.current
    val status = WindowInsets.statusBars
    val ime = WindowInsets.ime
    SubcomposeLayout(Modifier.fillMaxSize().imePadding()) { constraints ->
        // imePadding already removed the keyboard from these constraints. Read
        // insets in this pass so the editor and transcript share one viewport.
        val viewport = ChatViewport(
            constraints.maxHeight.toDp(), status.getTop(this).toDp(), chatIslandHeight,
            keyboard = ime.getBottom(this) > 0,
        )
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

// Capture only the transcript. The edge fades and floating controls draw above it.
@Composable
internal fun BoxScope.ChatTranscript(
    backdrop: CouiBackdrop,
    viewport: ChatViewport,
    dockDp: Dp,
    scrolled: Boolean,
    bands: ChatBands? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val singleRow = viewport.singleRow
    val bg = if (LocalDark.current) palette.background else palette.surface
    val level = LocalGlassLevel.current
    val topFade = viewport.header + 3.dp
    val bottomFade = dockDp + 14.dp
    val capture = when {
        singleRow -> Modifier
        bands != null -> bands.body
        level > 0 || bg.alpha < 1f -> Modifier.glassBackdrop(backdrop, level)
        // No glass reader needs pixels beneath the opaque part of each fade.
        // Round inward to preserve every partially transparent scanline.
        else -> Modifier.drawWithContent {
            val top = floor(topFade.roundToPx().coerceAtMost(size.height.toInt()) * HeaderOpaqueEnd)
            val bottom = floor(bottomFade.roundToPx().coerceAtMost(size.height.toInt()) * (1f - DockOpaqueStart))
            clipRect(top = top, bottom = size.height - bottom) { this@drawWithContent.drawContent() }
        }
    }
    Box(
        Modifier.fillMaxSize()
            // The compact keyboard strip and single-row editor are solid. The
            // task dock is clipped away, so no visible control can sample this layer.
            .then(capture)
            .background(bg)
            .then(if (singleRow) Modifier.padding(top = viewport.status, bottom = dockDp)
                .clipToBounds() else Modifier),
        content = content,
    )
    if (bands != null) {
        // Clip the replay only. The inner COUI layer must still record the
        // entire band for the controls to sample beneath the opaque fades.
        val upper = if (bg.alpha < 1f) Modifier else Modifier.drawWithContent {
            val hidden = floor(topFade.roundToPx() * HeaderOpaqueEnd)
            clipRect(top = hidden) { this@drawWithContent.drawContent() }
        }
        val lower = if (bg.alpha < 1f) Modifier else Modifier.drawWithContent {
            val hidden = floor(bottomFade.roundToPx() * (1f - DockOpaqueStart))
            clipRect(bottom = size.height - hidden) { this@drawWithContent.drawContent() }
        }
        bands.top?.let { Spacer(upper.then(it).align(Alignment.TopCenter)) }
        Spacer(lower.then(bands.bottom).align(Alignment.BottomCenter))
    }
    if (singleRow && scrolled) {
        // Fade only the clipped leading edge, leaving the last full line legible.
        val fade = ((viewport.usable - dockDp) / 3).coerceIn(0.dp, 12.dp)
        Box(Modifier.fillMaxWidth().padding(top = viewport.status).height(fade)
            .background(remember(bg) { Brush.verticalGradient(listOf(bg, bg.copy(alpha = 0f))) }))
    }
    if (!singleRow) Box(
        Modifier.fillMaxWidth()
            .height(topFade)
            .background(remember(bg) {
                Brush.verticalGradient(
                    0f to bg,
                    HeaderOpaqueEnd to bg,
                    .77f to bg.copy(alpha = .58f),
                    1f to bg.copy(alpha = 0f),
                )
            })
    )
    if (!singleRow) Box(
        Modifier.align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(bottomFade)
            .background(remember(bg) {
                Brush.verticalGradient(
                    0f to bg.copy(alpha = 0f), 1f / 3f to bg.copy(alpha = .76f),
                    DockOpaqueStart to bg, 1f to bg,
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
