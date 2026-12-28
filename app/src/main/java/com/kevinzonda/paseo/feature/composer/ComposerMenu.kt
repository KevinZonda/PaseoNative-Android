package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import com.kevinzonda.paseo.feature.workspace.DraftPlacement
import com.kevinzonda.paseo.feature.workspace.Placement

// Both sheets use "mode" for different tabs. Keep the mapping at the sheet boundary.
internal enum class ComposerPanel(val tab: String = "", val remote: Boolean = true) {
    Model("model"), Mode("mode"), Thinking("thinking"), Provider,
    Work("work"), Options("options"), Placement("mode"),
    Usage(remote = false), Connection(remote = false), More(remote = false), Title(remote = false),
}

internal fun modelPanel(tab: String) = when (tab) {
    "mode" -> ComposerPanel.Mode
    "thinking" -> ComposerPanel.Thinking
    "provider" -> ComposerPanel.Provider
    else -> ComposerPanel.Model
}

internal class ComposerMenu(private val connected: () -> Boolean) {
    var panel by mutableStateOf<ComposerPanel?>(null)
        private set

    fun open(next: ComposerPanel) {
        if (!next.remote || connected()) panel = next
    }

    // The caller already checked the connection when opening the sheet or submitting.
    fun select(next: ComposerPanel) { panel = next }
    fun switchModel(tab: String) = select(modelPanel(tab))
    fun close() { panel = null }

    fun visible(online: Boolean) = panel?.takeIf { online || !it.remote }
}

@Composable
internal fun rememberComposerMenu(online: Boolean, connected: () -> Boolean): ComposerMenu {
    val check by rememberUpdatedState(connected)
    val menu = remember { ComposerMenu { check() } }
    val current = menu.panel
    if (!online && current?.remote == true) LaunchedEffect(current) {
        if (menu.panel == current) menu.close()
    }
    return menu
}

// The chips and Send must point to the same step when the draft is incomplete.
internal class DraftTargets(placement: DraftPlacement, hasProvider: Boolean, profileIssue: Boolean) {
    val settings = if (!hasProvider && !profileIssue) ComposerPanel.Provider else ComposerPanel.Model
    val work = if (placement.mode == Placement.Directory && !placement.hasProject &&
        placement.cwd.isNotBlank()) ComposerPanel.Options else ComposerPanel.Work
    val branch = when (placement.mode) {
        Placement.Current, Placement.Directory -> ComposerPanel.Placement
        else -> ComposerPanel.Options
    }
    val required = when {
        !placement.ready && (placement.hasProject || placement.newBranch || placement.isPr) -> ComposerPanel.Options
        !placement.ready -> work
        !hasProvider || profileIssue -> settings
        else -> null
    }
}
