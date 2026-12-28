package com.kevinzonda.paseo.navigation

import androidx.compose.runtime.*
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.host.foregroundAgents
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.id

internal data class LaunchTab(val workspace: String, val tab: WorkspaceTab)

internal fun TabBook.launchTab(): LaunchTab? {
    // Older books only recorded a selection per workspace. Don't guess between projects.
    val workspace = lastWorkspace ?: groups.keys.singleOrNull() ?: return null
    val tab = get(workspace).current ?: return null
    return LaunchTab(workspace, tab)
}

// View-model lifetime: Back to overview, reconnects and rotating a phone into split mode must
// never trigger the startup choice again. Explicit input also wins during a slow connection.
internal class TabletLaunch {
    var pending by mutableStateOf(true)
        private set

    fun firstPairing() {
        pending = true
    }

    fun cancel() {
        pending = false
    }

    fun claim(split: Boolean, page: Page, ready: Boolean): Boolean {
        if (!pending) return false
        if (!split || page != Page.Home) {
            cancel()
            return false
        }
        if (!ready) return false
        cancel()
        return true
    }
}

internal fun LaunchTab.foregroundAgent(agents: List<Json>): Json? =
    agents.firstOrNull {
        tab.kind == TabKind.Agent && it.id == tab.id && it.str("workspaceId") == workspace &&
            it.str("archivedAt").isBlank() && NavigationFilter.All.accepts(it, emptySet())
    }

@Composable
internal fun RestoreTabletLaunch(m: PaseoModel) {
    val launch = m.tabletLaunch
    if (!launch.pending) return
    val split = LocalWorkspaceLayout.current.split
    val owner = m.activeSession
    LaunchedEffect(split, owner, m.page, m.daemon, m.directoryTime) {
        if (owner == null || owner !== m.activeSession) {
            launch.cancel()
            return@LaunchedEffect
        }
        val online = owner.daemon != null
        val spaces = owner.spaces.foregroundSpaces()
        val saved = m.tabs.launchTab?.takeIf { saved ->
            saved.workspace.isEmpty() || spaces.any { it.id == saved.workspace }
        }
        val agent = saved?.foregroundAgent(owner.foregroundAgents)
        val draft = saved?.takeIf {
            it.tab.kind == TabKind.Draft && it.tab.key == m.tabs.selected(it.workspace)?.key
        }
        // A partial offline directory can't conclusively invalidate the last selection.
        val cached = m.directoryTime != 0L && (draft != null || agent != null && agent.id in owner.cachedIds)
        if (!launch.claim(split, m.page, online || cached)) return@LaunchedEffect
        when {
            draft != null -> m.tabs.resume(draft.workspace)
            agent != null -> m.openChat(agent, acknowledge = false)
            else -> {
                m.workspaceId = saved?.workspace ?: spaces.firstOrNull()?.id.orEmpty()
                m.navigate(Page.NewChat)
            }
        }
    }
}
