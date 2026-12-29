package com.kevinzonda.paseo.navigation

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.chatIslandHeight
import com.kevinzonda.paseo.feature.host.ConnectionIcon
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ChatFilesAction(drawer: SidePanelState, scope: CoroutineScope) {
    val panels = LocalTabletPanels.current
    val showingFiles = drawer.target == PanelSide.Files &&
        (panels == null || panels.selected == TabletPaneKind.Files)
    Action(
        I.ViewSidebar, ui("文件与改动"),
        Modifier.size(48.dp).semantics { selected = showingFiles },
        tint = if (showingFiles) accent else ink,
    ) {
        scope.launch { if (showingFiles) drawer.close() else drawer.files() }
    }
}

// Keep the title at its committed width until the pane settles. During a drag
// the moving drawer carries the glyph, but never a second clickable action.
@Composable
internal fun SessionPaneAction(inDrawer: Boolean, size: Dp = 44.dp) {
    val toggle = LocalSessionToggle.current ?: return
    val reveal = LocalSessionReveal.current
    val shown = LocalSessionsShown.current
    if (inDrawer && reveal == null || !inDrawer && shown && reveal != null) return
    val settled by remember(shown, reveal) {
        derivedStateOf {
            reveal == null || reveal() == (if (shown) 1f else 0f)
        }
    }
    val mirror = LocalLayoutDirection.current == LayoutDirection.Ltr
    val modifier = Modifier.size(size).graphicsLayer {
        scaleX = if (mirror) -1f else 1f
        if (reveal != null) {
            val handoff = (reveal() * 4f).coerceIn(0f, 1f)
            alpha = if (inDrawer) handoff else 1f - handoff
        }
    }
    val tint = if (inDrawer || shown) accent else ink
    if (settled && (!inDrawer || shown)) {
        Action(I.ViewSidebar, if (shown) ui("收起会话栏") else ui("展开会话栏"),
            modifier, tint, toggle)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(I.ViewSidebar, null, Modifier.size(22.dp), tint)
        }
    }
}

/**
 * The page reserves the same space at either end of the 40 dp transition. Only the material moves.
 * The child buttons keep their original touch coordinates.
 */
@Composable
fun ChatIsland(
    m: PaseoModel,
    a: Json?,
    backdrop: CouiBackdrop,
    progress: () -> Float,
    onDrawer: () -> Unit,
    onTabs: () -> Unit,
    tabCount: Int,
    onConnection: () -> Unit,
    draftTitle: String = "",
    draftProject: String = "",
    actions: @Composable RowScope.() -> Unit,
) {
    val motion = LocalMotion.current
    // Mount the glass only when visible. Intermediate offsets change the material
    // and button backgrounds in the drawing phase, leaving title and tabs alone.
    val joined by remember(progress) { derivedStateOf { progress() > 0f } }
    var pressed by remember { mutableStateOf(false) }
    var touch by remember { mutableStateOf(Offset.Unspecified) }
    val highlight =
        if (LocalDark.current) Color.White.copy(alpha = .11f) else Color.White.copy(alpha = .54f)
    val depth by
        animateFloatAsState(
            if (pressed && motion) 1f else 0f,
            if (!motion) snap() else if (pressed) tween(82) else spring(.72f, 580f),
            label = "Island press",
        )
    val height = LocalDensity.current.chatIslandHeight
    Box(
        Modifier.statusBarsPadding()
            .padding(top = 6.dp)
            .chatColumn(limit = LocalComposerWidth.current)
            .padding(horizontal = 14.dp)
            .fillMaxWidth()
            .height(height)
            .pointerInput(motion) {
                if (!motion) return@pointerInput
                awaitEachGesture {
                    touch =
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            .position
                    pressed = true
                    try {
                        waitForUpOrCancellation(pass = PointerEventPass.Initial)
                    } finally {
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (joined) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        val p = progress().coerceIn(0f, 1f)
                        alpha = p
                        if (motion) {
                            scaleX = 1f + .064f * (1f - p) - .012f * depth
                            scaleY = .88f + .12f * p - .032f * depth
                        }
                    }
                    .glass(backdrop, height / 2, m.glass)
                    .drawWithCache {
                        if (!motion || !touch.isSpecified || m.glass == 0)
                            return@drawWithCache onDrawBehind {}
                        val outline =
                            CouiShape(height / 2, cornerWeight = 2.22f)
                                .createOutline(size, layoutDirection, this)
                        val glow =
                            Brush.radialGradient(
                                listOf(highlight, highlight.copy(alpha = 0f)),
                                touch,
                                84.dp.toPx(),
                            )
                        onDrawBehind {
                            if (depth > 0f)
                                drawOutline(outline, glow, alpha = depth.coerceAtMost(1f))
                        }
                    }
            )
        }
        val fill = palette.surfaceVariant
        val buttonBackground = Modifier.drawWithCache {
            val outline = CircleShape.createOutline(size, layoutDirection, this)
            onDrawBehind {
                val alpha = 1f - progress().coerceIn(0f, 1f)
                if (alpha > 0f) drawOutline(outline, fill.copy(alpha = alpha))
            }
        }
        Row(
            Modifier.fillMaxSize().padding(horizontal = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!LocalWorkspaceLayout.current.split)
                Action(I.Menu, ui("切换会话"), Modifier.size(48.dp).then(buttonBackground), click = onDrawer)
            else SessionPaneAction(inDrawer = false)
            val workspace = m.space
            val project = if (a == null) draftProject
                else workspace?.let { it.str("projectDisplayName", it.title) }.orEmpty()
            val label = if (tabCount > 1) workspace?.title?.ifBlank { project } ?: project else project
            @Composable
            fun Title(modifier: Modifier) {
                ChatIslandTitle(
                    title = a?.title ?: draftTitle.ifBlank { ui("新建会话") },
                    project = label,
                    owner = m.activeSession, tabCount = tabCount, onTabs = onTabs, onConnection = onConnection,
                    modifier = modifier,
                )
            }
            // Only the optional tablet tab strip depends on the space left by the actions.
            if (LocalWorkspaceLayout.current.split && tabCount > 1 && LocalDensity.current.fontScale <= 1.35f) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (maxWidth < 340.dp) return@BoxWithConstraints Title(Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        WorkspaceTabStrip(m, Modifier.weight(1f), workspaceLabel = label)
                        Box(
                            Modifier.size(44.dp).tactile(onTabs, ui("连接状态"), onConnection)
                                .semantics { contentDescription = ui("{0}，{1} 个标签", ui("工作区标签"), tabCount) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(I.ExpandMore, null, Modifier.size(20.dp), muted) }
                    }
                }
            } else Title(Modifier.weight(1f))
            Row(
                if (LocalWorkspaceLayout.current.split) Modifier else buttonBackground,
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

// Both lines, including the status icon, share one tap and long-press target.
@Composable
internal fun ChatIslandTitle(
    title: String,
    project: String,
    owner: HostSession?,
    tabCount: Int,
    onTabs: () -> Unit,
    onConnection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabsLabel = ui("{0}，{1} 个标签", ui("工作区标签"), tabCount)
    Column(
        modifier.fillMaxHeight()
            .tactile(onTabs, ui("连接状态"), onConnection)
            .cancelClickOnDrag()
            .semantics {
                role = Role.Button
                stateDescription = tabsLabel
            }
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title, Modifier.weight(1f, fill = false),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = if (LocalWorkspaceLayout.current.split) 18.sp else 16.sp,
                lineHeight = 22.sp,
            )
            if (tabCount > 1)
                Text(
                    tabCount.coerceAtMost(99).toString(),
                    Modifier.padding(start = 6.dp).background(accent.copy(.12f), CircleShape)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    color = accent, fontSize = 11.sp, lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
            Icon(I.ExpandMore, null, Modifier.padding(start = 3.dp).size(16.dp), tint = muted)
        }
        val host = owner?.host?.name.orEmpty()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!LocalWorkspaceLayout.current.split && owner != null) {
                ConnectionIcon(owner)
                Spacer(Modifier.width(4.dp))
            }
            if (LocalWorkspaceLayout.current.split && tabCount > 1 && !LocalSessionsShown.current)
                WorkspaceCaption(project, host, compact = false)
            else Text(
                listOf(project, host).filter(String::isNotBlank).distinct().joinToString("  "),
                fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = muted,
            )
        }
    }
}
