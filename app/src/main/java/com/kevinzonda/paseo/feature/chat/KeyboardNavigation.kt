package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui

@Composable
internal fun KeyboardNavigation.Transcript(
    backdrop: CouiBackdrop,
    viewport: ChatViewport,
    dock: Dp,
    scrolled: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    // Resize the whole viewport so the clip, empty state and fade stay inside the message area.
    Box(Modifier.fillMaxSize().padding(start = side, top = top, end = side)) {
        ChatTranscript(backdrop, viewport, dock, scrolled, content)
    }
}

@Composable
internal fun KeyboardNavigation.ChatHeader(
    m: PaseoModel,
    agent: Json?,
    viewport: ChatViewport,
    backdrop: CouiBackdrop,
    progress: () -> Float,
    onDrawer: () -> Unit,
    onConnection: () -> Unit,
    draftTitle: String = "",
    draftProject: String = "",
    actions: @Composable RowScope.() -> Unit,
) {
    // Keep the tabs sheet mounted as it dismisses the keyboard and the full island returns.
    NavigationTabs(m) { count, open ->
        if (!viewport.singleRow) {
            // Scroll progress only invalidates this trigger, never the transcript or keyboard strip.
            ChatIsland(m, agent, backdrop, progress(), onDrawer, open, count, onConnection,
                draftTitle, draftProject, actions)
        } else if (this != KeyboardNavigation.Hidden) {
            val edges = this == KeyboardNavigation.Edges
            Row(
                Modifier.fillMaxWidth().padding(top = viewport.status)
                    .padding(horizontal = if (edges) 0.dp else 12.dp).height(KeyboardActionSize),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val toggle = LocalSessionToggle.current
                if (toggle == null && !LocalWorkspaceLayout.current.split) {
                    Action(I.Menu, ui("切换会话"), Modifier.size(KeyboardActionSize), click = onDrawer)
                } else if (toggle != null) {
                    val shown = LocalSessionsShown.current
                    Action(I.ViewSidebar, if (shown) ui("收起会话栏") else ui("展开会话栏"),
                        Modifier.size(KeyboardActionSize).graphicsLayer { scaleX = -1f },
                        tint = if (shown) accent else ink, click = toggle)
                }
                if (edges) {
                    Box(Modifier.size(KeyboardActionSize), contentAlignment = Alignment.Center) {
                        TabCount(count, ui("工作区标签"), open)
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    Row(
                        Modifier.weight(1f).fillMaxHeight()
                            .tactile(open, ui("连接状态"), onConnection)
                            .semantics {
                                role = Role.Button
                                stateDescription = ui("{0}，{1} 个标签", ui("工作区标签"), count)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(agent?.title ?: draftTitle.ifBlank { ui("新建会话") },
                            Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(I.ExpandMore, null, Modifier.size(20.dp), muted)
                    }
                }
                actions()
            }
        }
    }
}
