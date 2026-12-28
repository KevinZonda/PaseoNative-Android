package com.kevinzonda.paseo.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.archiveUndoDetail
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.delay

@Composable
fun Screen(
    m: PaseoModel,
    title: String,
    buttons: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        ControlSurface(Modifier) { backdrop ->
            com.itos.coui.topappbar.TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { Action(I.ArrowBack, ui("返回"), click = { m.back() }) },
                actions = buttons,
                windowInsets = WindowInsets(0, 0, 0, 0),
                backdrop = backdrop,
            )
        }
        content()
    }
}

@Composable
internal fun Notice(m: PaseoModel, modifier: Modifier) {
    val message = m.notice
    val context = LocalContext.current
    val manager = LocalAccessibilityManager.current
    val motion = LocalMotion.current
    val undo = message.undoArchive
    var confirming by remember(undo) { mutableStateOf(false) }
    val stale = undo != null && !undo.available(m)
    if (confirming && undo != null && !stale) {
        Confirm(ui("撤销工作区归档？"), archiveUndoDetail(undo.client, undo.title), { confirming = false }) {
            undo.confirm(m)
        }
    }
    val pending = undo != null && undo.archivedAt.isBlank()
    LaunchedEffect(message, manager, confirming, stale, pending) {
        if (stale) {
            if (m.notice == message) m.error = ""
            return@LaunchedEffect
        }
        if (message.text.isBlank() || confirming || pending) return@LaunchedEffect
        val duration = if (undo != null) 8000L else 5000L
        delay(
            manager?.calculateRecommendedTimeoutMillis(
                duration,
                containsText = true,
                containsControls = true,
            ) ?: duration
        )
        if (m.notice == message) m.error = ""
    }
    AnimatedContent(
        targetState = message,
        modifier = modifier.padding(horizontal = 16.dp),
        transitionSpec = {
            val ms = if (motion) 170 else 0
            (fadeIn(tween(ms)) + slideInVertically(tween(ms)) { it / 4 }) togetherWith
                fadeOut(tween(ms / 2)) using
                null
        },
        label = "Notice",
    ) { value ->
        if (value.text.isNotBlank()) {
            Row(
                Modifier.widthIn(max = 520.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .shadow(6.dp, CouiShape(22.dp))
                    .background(ink)
                    .padding(start = 16.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    value.text,
                    Modifier.weight(1f, fill = false)
                        .heightIn(max = 180.dp)
                        .then(if (value.file == null) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(vertical = 12.dp),
                    color = palette.surface,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = if (value.file == null) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                PaseoButton(
                    onClick = {
                        if (m.notice == value) {
                            if (value.undoArchive != null) confirming = true
                            else m.error = value.file?.open(context).orEmpty()
                        }
                    },
                    style = CouiButtonStyle.Transparent,
                    colors = CouiButtonDefaults.transparentColors().copy(content = palette.surface),
                ) {
                    val label = when {
                        value.undoArchive != null -> ui("撤销归档")
                        value.file != null -> ui("打开")
                        else -> ui("关闭")
                    }
                    com.itos.coui.text.Text(text = label, kind = CouiTextKind.Button)
                }
                if (value.file != null || value.undoArchive != null) {
                    Action(I.Close, ui("关闭"), tint = palette.surface) {
                        if (m.notice == value) m.error = ""
                    }
                }
            }
        }
    }
}
