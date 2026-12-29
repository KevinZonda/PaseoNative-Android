package com.kevinzonda.paseo.navigation

import androidx.compose.runtime.*
import com.kevinzonda.paseo.*

internal class NavigationController(private val model: PaseoModel) {
    var page by mutableStateOf(Page.Home)
    var previous by mutableStateOf(Page.Home)
    private val history = mutableStateListOf<Page>()
    val navigationPages: List<Page>
        get() = pageStack(history, page)

    // A button/key pop may keep the outgoing chat on screen for the exit transition.
    // Only retire that selection after its last composition has actually left.
    private var chatWindows = 0
    private var leavingChat = false

    fun mountChat() { chatWindows++ }

    fun unmountChat() {
        chatWindows--
        if (chatWindows == 0 && leavingChat) {
            model.clearSelection()
            model.releaseTimeline()
        }
    }

    var commandQuery = ""
        private set

    fun navigate(to: Page, initialQuery: String = "") {
        if (
            model.daemon == null &&
                to !in listOf(
                    Page.Home, Page.Chat, Page.NewChat, Page.Search, Page.CommandCenter,
                    Page.Settings, Page.Appearance, Page.TabletLayout, Page.Diagnostics, Page.Hosts,
                    Page.About, Page.Licenses, Page.Document,
                )
        ) {
            model.error = ui("请先连接主机")
            return
        }
        if (to == Page.NewChat) {
            if (!model.canSwitch(sameHostNavigation = true)) {
                model.forkContext = null
                return
            }
            model.tabs.newDraft()
            return
        }
        if (to == Page.Terminal) {
            model.tabs.showTerminals()
            return
        }
        if (to == page) return
        if (to == Page.CommandCenter) commandQuery = initialQuery
        if (to == Page.Home || to == Page.Chat) history.clear() else history.add(page)
        if (to != Page.NewChat) model.forkContext = null
        previous = page
        page = to
    }

    fun enterWorkspacePage(to: Page) {
        if (model.agentId.isNotBlank()) {
            model.clearSelection()
            model.releaseTimeline()
        }
        history.clear()
        model.forkContext = null
        previous = page
        page = to
    }

    fun back() {
        if (page == Page.NewChat || page == Page.Terminal) {
            model.tabs.back()
            return
        }
        if (page == Page.Chat) {
            if (chatWindows == 0) home()
            else {
                leavingChat = true
                navigate(Page.Home)
            }
            return
        }
        model.forkContext = null
        page = history.removeLastOrNull() ?: Page.Home
    }

    fun home() {
        navigate(Page.Home)
        model.clearSelection()
        model.releaseTimeline()
    }

    fun reset() {
        history.clear()
        page = Page.Home
        previous = Page.Home
    }

    fun keepChat() { leavingChat = false }
}
