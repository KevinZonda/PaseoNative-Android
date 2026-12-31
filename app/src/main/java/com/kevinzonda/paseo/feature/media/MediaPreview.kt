package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.core.view.WindowCompat
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.FloatingAction
import com.kevinzonda.paseo.design.FloatingVisibility
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.ui

@Composable
internal fun MediaPreviewDialog(close: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DarkPreviewBars()
        Box(Modifier.fillMaxSize().background(Color.Black), content = content)
    }
}

@Composable
internal fun DarkPreviewBars() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        val status = insets?.isAppearanceLightStatusBars ?: false
        val navigation = insets?.isAppearanceLightNavigationBars ?: false
        insets?.isAppearanceLightStatusBars = false
        insets?.isAppearanceLightNavigationBars = false
        onDispose {
            insets?.isAppearanceLightStatusBars = status
            insets?.isAppearanceLightNavigationBars = navigation
        }
    }
}

internal fun Modifier.previewPill(): Modifier {
    val shape = CouiShape(26.dp)
    return clip(shape)
        .background(Color(0xC42B2B2D))
        .border(.7.dp, Color.White.copy(alpha = .17f), shape)
}

@Composable
internal fun BoxScope.MediaPreviewHeader(
    title: String,
    back: () -> Unit,
    counter: String? = null,
    visible: Boolean = true,
    action: (@Composable () -> Unit)? = null,
) {
    FloatingVisibility(visible, Modifier.align(Alignment.TopCenter), Alignment.Top) {
        PreviewHeaderLayout(title, back, counter, action)
    }
}

@Composable
internal fun PreviewHeaderLayout(
    title: String,
    back: () -> Unit,
    counter: String?,
    action: (@Composable () -> Unit)?,
    document: Boolean = false,
) {
    val tint = if (document) ink else Color.White
    val pill = if (document) {
        val shape = CouiShape(26.dp)
        Modifier.clip(shape).background(palette.surfaceVariant)
            .border(.7.dp, palette.outlineVariant, shape)
    } else Modifier.previewPill()
    Layout(
        modifier = Modifier.fillMaxWidth()
            .then(if (document) Modifier else Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            ))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        content = {
            FloatingAction(I.ArrowBack, if (document) ui("退出全屏") else ui("返回"), pill, tint, back)
            Row(
                Modifier.widthIn(max = 360.dp).then(pill).padding(14.dp, 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    Modifier.weight(1f, fill = false),
                    color = tint,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (counter != null)
                    Text(
                        counter,
                        Modifier.padding(start = 10.dp),
                        color = Color.White.copy(alpha = .78f),
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
            }
            Box(if (document) pill else Modifier) { action?.invoke() }
        },
    ) { children, bounds ->
        // The selection action changes width with its label. Keep the same clearance on both
        // sides of the title and allow long filenames to ellipsize inside that centered slot.
        val free = bounds.copy(minWidth = 0, minHeight = 0)
        val width = bounds.maxWidth
        val gap = 10.dp.roundToPx()
        val backButton = children[0].measure(free)
        val actionLimit = ((width - 72.dp.roundToPx()) / 2 - gap).coerceAtLeast(backButton.width)
        val end = children[2].measure(free.copy(maxWidth = actionLimit))
        val side = maxOf(backButton.width, end.width) + gap
        val pill = children[1].measure(free.copy(maxWidth = (width - 2 * side).coerceAtLeast(0)))
        val height = maxOf(backButton.height, end.height, pill.height)
        layout(width, height) {
            backButton.placeRelative(0, (height - backButton.height) / 2)
            pill.placeRelative((width - pill.width) / 2, (height - pill.height) / 2)
            end.placeRelative(width - end.width, (height - end.height) / 2)
        }
    }
}
