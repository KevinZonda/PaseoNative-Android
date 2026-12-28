package com.kevinzonda.paseo.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.design.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Fold choices persist per host, but each visible sidebar owns its transient row fades.
internal class ProjectFolds(
    private val expansion: WorkspaceExpansion,
    private val host: String,
    private val motion: Boolean,
    private val scope: CoroutineScope,
) {
    private val fades = mutableStateMapOf<String, AnimationState<Float, AnimationVector1D>>()

    fun collapsed(key: String) = key in expansion.foldedProjects(host)
    fun closing(key: String) = fades[key]

    fun toggle(key: String) {
        val updated = expansion.toggleProject(host, key)
        if (key !in updated) fades.remove(key)
        else if (motion) {
            // Fade before removing rows so offscreen projects don't jump into place.
            val fade = AnimationState(1f)
            fades[key] = fade
            scope.launch {
                fade.animateTo(0f, tween(PaseoMotion.Fade / 2))
                if (fades[key] === fade) fades.remove(key)
            }
        }
    }
}

@Composable
internal fun rememberProjectFolds(expansion: WorkspaceExpansion, host: String): ProjectFolds {
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    return remember(expansion, host, motion) { ProjectFolds(expansion, host, motion, scope) }
}

internal fun LazyListScope.projectRows(
    project: NavigationProject,
    daemon: Daemon?,
    folds: ProjectFolds,
    canFold: Boolean,
    narrow: Boolean,
    more: () -> Unit,
    create: () -> Unit,
    content: LazyListScope.(AnimationState<Float, AnimationVector1D>?) -> Unit,
) {
    val collapsed = canFold && folds.collapsed(project.key)
    item("project/" + project.key) {
        val single = project.workspaces.size == 1
        NavigationHeading(
            Modifier.navigationRow(this).fillMaxWidth()
                .heightIn(min = 48.dp),
            narrow = narrow,
            tabs = 0,
            resume = {},
            actions = single && project.first.id.isNotEmpty(),
            more = more,
            toggle = if (canFold) ({ folds.toggle(project.key) }) else null,
            create = create,
        ) {
            val angle by
                animateFloatAsState(
                    if (collapsed) -90f else 0f,
                    animationSpec = if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                    label = "collapse",
                )
            Row(
                Modifier.weight(1f)
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                    NavigationLogo(project, daemon)
                }
                Column(Modifier.weight(1f, false).padding(end = 6.dp)) {
                    Text(
                        project.name,
                        fontSize = 15.sp,
                        color = ink.copy(alpha = .84f),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (narrow) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!project.nested)
                        project.first.workspaceWaitingLabel()?.let { Hint(it) }
                }
                if (project.first.str("pinnedAt").isNotBlank())
                    Icon(I.PushPin, ui("已置顶"), Modifier.size(14.dp), tint = accent)
                if (canFold)
                    Icon(
                        I.ExpandMore,
                        if (collapsed) ui("展开") else ui("收起"),
                        Modifier.size(17.dp).rotate(angle),
                        tint = muted,
                    )
                val animate = LocalMotion.current
                AnimatedVisibility(
                    collapsed,
                    enter = if (animate) expandHorizontally(tween(PaseoMotion.Move)) +
                        fadeIn(tween(PaseoMotion.Fade)) else EnterTransition.None,
                    exit = if (animate) shrinkHorizontally(tween(PaseoMotion.Move)) +
                        fadeOut(tween(PaseoMotion.Fade)) else ExitTransition.None,
                ) { Hint("  " + displayCount(project.count)) }
            }
        }
    }
    val closing = if (collapsed) folds.closing(project.key) else null
    if (!collapsed || closing != null) content(closing)
}

internal fun LazyListScope.workspaceDetails(
    project: NavigationProject,
    w: Json,
    narrow: Boolean,
    closing: AnimationState<Float, AnimationVector1D>?,
    tabs: Int,
    resume: () -> Unit,
    more: () -> Unit,
    create: () -> Unit,
) {
    if (project.nested)
        item("workspace/" + w.id) {
            NavigationHeading(
                Modifier.navigationRow(this, closing).fillMaxWidth()
                    .heightIn(min = 36.dp),
                narrow = narrow,
                tabs = tabs,
                resume = resume,
                actions = project.workspaces.size > 1,
                more = more,
                create = create,
            ) {
                Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                    Icon(I.AccountTree, null, Modifier.size(16.dp), tint = muted)
                }
                Column(Modifier.weight(1f).padding(end = 9.dp)) {
                    Text(
                        w.title,
                        fontSize = 13.sp,
                        color = muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    w.workspaceWaitingLabel()?.let { Hint(it) }
                }
            }
        }
    if (w.values("labels").isNotEmpty())
        item("labels/" + w.id) {
            Row(
                Modifier.navigationRow(this, closing).horizontalScroll(rememberScrollState())
                    .padding(start = 14.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                w.values("labels").forEach { Tag(it) }
            }
        }
}
