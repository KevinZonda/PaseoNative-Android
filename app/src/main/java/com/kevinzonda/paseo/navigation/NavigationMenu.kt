package com.kevinzonda.paseo.navigation

// Keep only the identity. Resolve the current workspace or agent again after a directory refresh.
internal sealed interface NavigationMenu {
    data object Filter : NavigationMenu
    data object Hosts : NavigationMenu
    data object Connection : NavigationMenu
    data object More : NavigationMenu
    data object OpenHostProject : NavigationMenu
    data object ImportHost : NavigationMenu
    data class Project(val key: String, val create: Boolean) : NavigationMenu
    data class RemoteAgent(val hostId: String, val agentId: String) : NavigationMenu
    data class Draft(val workspaceId: String, val draftKey: String) : NavigationMenu
    data class Workspace(val id: String, val action: WorkspaceAction = WorkspaceAction.Menu) : NavigationMenu
    data class Agent(val id: String, val action: AgentAction = AgentAction.Menu) : NavigationMenu
}

internal enum class WorkspaceAction { Menu, Labels, Rename, Import, Editor, BulkArchive }
internal enum class AgentAction { Menu, Rename, Archive }

internal fun workspaceMenu(id: String, online: Boolean): NavigationMenu =
    if (online) NavigationMenu.Workspace(id) else NavigationMenu.Connection

internal fun NavigationMenu.requiresConnection() = when (this) {
    is NavigationMenu.Workspace, NavigationMenu.OpenHostProject, NavigationMenu.ImportHost -> true
    is NavigationMenu.Agent -> action != AgentAction.Menu
    is NavigationMenu.Project, is NavigationMenu.RemoteAgent, is NavigationMenu.Draft,
    NavigationMenu.Filter, NavigationMenu.Hosts, NavigationMenu.Connection,
    NavigationMenu.More -> false
}
