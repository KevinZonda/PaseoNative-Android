package com.kevinzonda.paseo.feature.workspace

import androidx.compose.runtime.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.core.protocol.createTerminal
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.feature.composer.DraftDelivery
import com.kevinzonda.paseo.feature.composer.SendPhase
import com.kevinzonda.paseo.feature.host.foregroundAgents
import com.kevinzonda.paseo.feature.terminal.canWriteTerminal
import com.kevinzonda.paseo.navigation.LaunchTab
import com.kevinzonda.paseo.navigation.launchTab
import com.kevinzonda.paseo.navigation.readNavigationTabs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/** Kept on the view model so disposing a page never submits a draft or tears down a shell. */
internal class WorkspaceTabs(private val m: PaseoModel) {
    private var host = ""
    private var legacy = emptyList<String>()
    private var book by mutableStateOf(TabBook())
    // Capture before reconciliation can replace a deleted conversation with a neighbouring tab.
    var launchTab: LaunchTab? = null
        private set
    private var pending: Job? = null
    private var dirty = false
    var creatingTerminal by mutableStateOf(false)
        private set

    val deliveries = mutableStateMapOf<String, DraftDelivery>()
    val submitting get() = draft?.let { deliveries[it.id]?.active } == true
    val creatingDrafts get() = deliveries.values.any { it.active }
    // The mode and draft belong to the same terminal, even while its view is disposed.
    private data class TerminalInput(val text: String = "", val commandMode: Boolean = true)
    private val commands = mutableStateMapOf<Pair<String, String>, TerminalInput>()
    private val exits = mutableStateMapOf<String, Boolean>()
    var terminalId by mutableStateOf("")
        private set

    private var lastTab by mutableStateOf<Pair<String, String>?>(null)

    private fun returnTab(): WorkspaceTab? {
        val prev = lastTab ?: return null
        if (prev.first != m.workspaceId) return null
        return group.tabs.find { it.key == prev.second && it.key != group.selected }
    }

    val canReturnToTab get() = returnTab() != null

    val group
        get() = book[m.workspaceId]

    val draft
        get() = group.current?.takeIf { it.kind == TabKind.Draft }

    fun selected(workspace: String) = book[workspace].current

    fun groupFor(workspace: String) = book[workspace]

    fun size(workspace: String) = book[workspace].tabs.size

    fun forgetCommands(uid: String) {
        commands.keys.filter { it.first == uid }.forEach { commands.remove(it) }
    }

    fun command(id: String) = commands[host to id]?.text.orEmpty()

    fun commandMode(id: String) = commands[host to id]?.commandMode ?: true

    fun commandMode(id: String, enabled: Boolean) {
        updateInput(id, TerminalInput(command(id), enabled))
    }

    fun command(id: String, text: String) {
        updateInput(id, TerminalInput(text, commandMode(id)))
    }

    private fun updateInput(id: String, input: TerminalInput) {
        if (input.text.isEmpty() && input.commandMode) commands.remove(host to id)
        else commands[host to id] = input
    }

    fun ended(id: String) = exits[id] == true

    fun exited(id: String) {
        if (id.isNotBlank()) exits[id] = true
    }

    fun attach(uid: String) {
        host = uid
        val raw = runCatching {
            m.storage.load("work-tabs/$uid")
        }.onFailure { m.error = ui("无法读取工作区标签") }.getOrDefault("")
        book =
            if (raw.isBlank()) TabBook()
            else
                runCatching { TabBook.decode(raw) }
                    .onFailure { m.error = ui("无法恢复工作区标签") }
                    .getOrDefault(TabBook())
        launchTab = book.launchTab()
        legacy = readNavigationTabs(m, uid)
    }

    fun detach() {
        flush()
        host = ""
        launchTab = null
        legacy = emptyList()
        book = TabBook()
        exits.clear()
        terminalId = ""
        lastTab = null
        creatingTerminal = false
        deliveries.clear()
    }

    private fun update(value: TabBook, defer: Boolean = false) {
        if (book == value || host.isBlank()) return
        book = value
        dirty = true
        pending?.cancel()
        if (defer)
            pending = m.act {
                delay(350)
                flush()
            }
        else flush()
    }

    fun flush() {
        if (!dirty || host.isBlank()) return
        runCatching { m.storage.save("work-tabs/$host", book.encode()) }
            .onSuccess { dirty = false }
            .onFailure { m.error = ui("工作区标签或草稿保存失败") }
    }

    fun reconcile(complete: Boolean) {
        var next = book
        if (legacy.isNotEmpty()) {
            for ((space, old) in TabBook.migrate(legacy, m.foregroundAgents).groups) {
                val already = next[space]
                val merged = (already.tabs + old.tabs).distinctBy { it.key }
                next =
                    next.put(
                        space,
                        WorkspaceGroup(merged, already.selected.ifBlank { old.selected }),
                    )
            }
        }
        if (complete) {
            val agents = m.agentsById
            for ((space, group) in next.groups) {
                val stale =
                    group.tabs.filter {
                        it.kind == TabKind.Agent && agents[it.id]?.str("workspaceId") != space
                    }
                if (stale.isNotEmpty())
                    next = next.put(space, group.close(stale.map { it.key }.toSet()))
            }
        }
        update(next)
        if (!dirty && legacy.isNotEmpty()) {
            val remaining =
                if (complete) emptyList() else legacy - m.agents.mapTo(mutableSetOf()) { it.id }
            if (remaining.size != legacy.size) {
                val encoded =
                    if (remaining.isEmpty()) "" else org.json.JSONArray(remaining).toString()
                runCatching { m.storage.save("tabs/$host", encoded) }
                    .onSuccess { legacy = remaining }
            }
        }
    }

    fun removeAgent(id: String) {
        val key = WorkspaceTab(TabKind.Agent, id).key
        var next = book
        for ((space, group) in book.groups) if (group.tabs.any { it.key == key })
            next = next.put(space, group.close(setOf(key)))
        update(next)
    }

    fun agent(a: Json) {
        lastTab = null
        terminalId = ""
        update(book.enter(a.str("workspaceId"), WorkspaceTab(TabKind.Agent, a.id)))
    }

    // A workspace shortcut may restore a draft or foreground session. Background sessions
    // are still accessible from the explicit session list or a user-selected tab.
    fun canResumeForeground(workspace: String): Boolean {
        val tab = selected(workspace) ?: return false
        return tab.kind != TabKind.Agent ||
            m.foregroundAgents.any { it.id == tab.id && it.str("workspaceId") == workspace }
    }

    fun resume(workspace: String) {
        val tab = selected(workspace) ?: return
        switch(workspace, tab)
    }

    fun switch(workspace: String, tab: WorkspaceTab) {
        if (book[workspace].tabs.none { it.key == tab.key }) return
        if (m.workspaceId != workspace) m.home()
        m.workspaceId = workspace
        switch(tab)
    }

    private fun rememberReturn() {
        if (m.page in listOf(Page.Chat, Page.NewChat, Page.Terminal)) {
            group.current?.let { lastTab = m.workspaceId to it.key }
        } else lastTab = null
    }

    fun back() {
        val dest = returnTab()
        lastTab = null
        if (dest != null) {
            switch(dest)
            lastTab = null
            return
        }
        m.home()
    }

    fun switch(tab: WorkspaceTab) {
        val live = group.tabs.find { it.key == tab.key } ?: return
        // A remembered tab can be selected while its page is not on screen (e.g. from Home).
        if (live.key == group.selected && when (live.kind) {
                TabKind.Agent -> m.page == Page.Chat && m.agentId == live.id
                TabKind.Draft -> m.page == Page.NewChat
                TabKind.Terminal -> m.page == Page.Terminal && terminalId == live.id
            }) return
        if (live.kind == TabKind.Agent) {
            val agent = m.activeSession?.findAgent(m.workspaceId, live.id)
            if (agent != null) m.open(agent) else m.error = ui("当前无法打开这条会话")
            return
        }
        rememberReturn()
        update(book.enter(m.workspaceId, live))
        terminalId = if (live.kind == TabKind.Terminal) live.id else ""
        m.enterWorkspacePage(if (live.kind == TabKind.Terminal) Page.Terminal else Page.NewChat)
    }

    fun isEmptyDraft(tab: WorkspaceTab) =
        tab.hasOnlyDraftDefaults() && !m.hasFiles("draft/${tab.id}")

    // Only explicit creation reveals a group. Restoring tabs or receiving a host
    // refresh must not reopen a workspace the user just collapsed.
    private fun revealNewTab(workspace: String) {
        if (host.isBlank() || workspace.isBlank()) return
        val owner = m.pool[host] ?: return
        if (size(workspace) < 2 && owner.agents.none { it.str("workspaceId") == workspace }) return
        if (!m.workspaceExpansion.isExpanded(host, workspace))
            m.workspaceExpansion.toggle(host, workspace)
    }

    fun newDraft() {
        if (m.forkContext == null) {
            val empty = draft?.takeIf(::isEmptyDraft) ?: group.tabs.lastOrNull(::isEmptyDraft)
            if (empty != null) {
                switch(empty)
                revealNewTab(m.workspaceId)
                return
            }
        }
        rememberReturn()
        val recent = m.agent ?: m.foregroundAgents
            .filter { it.str("workspaceId") == m.workspaceId && it.str("archivedAt").isBlank() }
            .maxByOrNull { it.str("updatedAt") }
        val data =
            json(
                "provider" to recent?.str("provider"),
                "preferredModel" to recent?.str("model"),
                "fork" to m.forkContext,
                "message" to uuid(),
            )
        val tab = WorkspaceTab(TabKind.Draft, uuid(), draft = data.toString())
        update(book.enter(m.workspaceId, tab))
        revealNewTab(m.workspaceId)
        terminalId = ""
        m.enterWorkspacePage(Page.NewChat)
    }

    fun editDraft(id: String, data: Json) {
        val old = draft?.takeIf { it.id == id } ?: return
        if (deliveries[id]?.phase == SendPhase.Failed) deliveries.remove(id)
        update(
            book.enter(m.workspaceId, old.copy(title = data.str("title"), draft = data.toString())),
            true,
        )
    }

    fun renameDraft(workspace: String, key: String, title: String) {
        if (!m.canSwitch()) return
        val current = book[workspace]
        val tabs = current.tabs.map { tab ->
            if (tab.kind != TabKind.Draft || tab.key != key) tab
            else tab.copy(title = title, draft = tab.fields().put("title", title).toString())
        }
        update(book.put(workspace, current.copy(tabs = tabs)))
    }

    fun moveDraft(id: String, workspace: String, placement: Json? = null) {
        val old = draft?.takeIf { it.id == id } ?: return
        val fields = old.fields().resetPlacement(workspace, placement)
        val target = workspace.ifBlank { m.workspaceId }
        update(book.replace(m.workspaceId, old, target, old.copy(draft = fields.toString())))
        if (target != m.workspaceId) revealNewTab(target)
        m.workspaceId = target
    }

    // Asynchronous workspace creation and recovery must edit the submitted tab,
    // even if a different workspace or another draft is now selected.
    private fun submittedDraft(id: String) = book.groups.firstNotNullOfOrNull { (space, group) ->
        group.tabs.find { it.kind == TabKind.Draft && it.id == id }?.let { space to it }
    }

    fun recordRecovery(id: String, marker: Json) {
        val (space, old) = checkNotNull(submittedDraft(id))
        val changed = old.copy(draft = old.fields().put("creationRecovery", marker).toString())
        replaceSubmitted(space, old, space, changed)
    }

    fun placeSubmittedDraft(id: String, destination: String) {
        if (m.page == Page.NewChat && draft?.id == id) return moveDraft(id, destination)
        val (space, old) = checkNotNull(submittedDraft(id))
        val fields = old.fields().resetPlacement(destination, null)
        replaceSubmitted(space, old, destination, old.copy(draft = fields.toString()))
    }

    private fun replaceSubmitted(source: String, old: WorkspaceTab, destination: String, replacement: WorkspaceTab): Boolean {
        val activate = m.page == Page.NewChat && draft?.id == old.id
        var next = book.replace(source, old, destination, replacement)
        if (!activate) {
            val selected = book[destination].current
            if (selected != null && selected.key != old.key)
                next = next.enter(destination, selected)
            next = next.copy(lastWorkspace = book.lastWorkspace?.takeIf { it in next.groups })
        }
        update(next)
        return activate
    }

    fun created(id: String, agent: Json) {
        val (space, old) = submittedDraft(id) ?: return
        val activate = replaceSubmitted(space, old, agent.str("workspaceId"), WorkspaceTab(TabKind.Agent, agent.id))
        deliveries.remove(id)
        m.discardFiles("draft/$id")
        if (activate) m.open(agent)
        else if (agent.id !in m.agentsById) m.upsert(agent)
    }

    fun showTerminals() {
        if (!m.info.workspaceAllows("workspace.read")) return
        rememberReturn()
        terminalId = ""
        m.enterWorkspacePage(Page.Terminal)
    }

    fun terminal(term: Json) {
        val workspace = m.workspaceId
        if (term.id.isBlank() || term.str("workspaceId", workspace) != workspace) return
        rememberReturn()
        val tab = WorkspaceTab(TabKind.Terminal, term.id, term.title)
        val isNew = group.tabs.none { it.key == tab.key }
        update(book.enter(workspace, tab))
        if (isNew) revealNewTab(workspace)
        exits.remove(term.id)
        terminalId = term.id
        m.enterWorkspacePage(Page.Terminal)
    }

    fun snapshot(workspace: String, terminals: List<Json>) {
        val current = book[workspace]
        val all = terminals.associateBy { it.id }
        val tabs =
            current.tabs.map { tab ->
                if (tab.kind != TabKind.Terminal) return@map tab
                val term = all[tab.id]
                if (term == null) {
                    exited(tab.id)
                    tab
                } else {
                    exits.remove(tab.id)
                    tab.copy(title = term.title)
                }
            }
        update(book.put(workspace, current.copy(tabs = tabs)))
    }

    fun createTerminal(profile: Json? = null) {
        if (!m.info.canWriteTerminal()) return
        val workspace = m.space ?: return
        val c = m.daemon ?: return
        if (creatingTerminal) return
        creatingTerminal = true
        val before = group.selected
        val page = m.page
        m.act {
            try {
                val term = c.createTerminal(workspace, m.info, profile)
                if (
                    c !== m.daemon ||
                        term.id.isBlank() ||
                        term.str("workspaceId", workspace.id) != workspace.id
                )
                    return@act
                if (workspace.id == m.workspaceId && before == group.selected && page == m.page)
                    terminal(term)
                else {
                    val tab = WorkspaceTab(TabKind.Terminal, term.id, term.title)
                    val group = book[workspace.id]
                    val added =
                        group.select(tab).copy(selected = group.selected.ifBlank { tab.key })
                    update(book.put(workspace.id, added))
                }
            } finally {
                creatingTerminal = false
            }
        }
    }

    fun closeDraft(workspace: String, tab: WorkspaceTab, confirmed: Boolean = false) {
        if (!m.canSwitch() || tab.kind != TabKind.Draft || tab !in book[workspace].tabs) return
        if (!confirmed && !isEmptyDraft(tab)) return
        close(workspace, setOf(tab.key))
    }

    fun clearEmptyDrafts(workspace: String) {
        if (!m.canSwitch()) return
        val keys = book[workspace].tabs.filter(::isEmptyDraft).mapTo(mutableSetOf()) { it.key }
        if (keys.isNotEmpty()) close(workspace, keys)
    }

    fun close(keys: Set<String>) = close(m.workspaceId, keys)

    private fun close(workspace: String, keys: Set<String>) {
        if (m.submittingAnywhere) {
            m.error = ui("请等待发送完成")
            return
        }
        val current = book[workspace]
        current.tabs
            .filter { it.key in keys && it.kind == TabKind.Draft }
            .forEach { deliveries.remove(it.id); m.discardFiles("draft/${it.id}") }
        val next = current.close(keys)
        update(book.put(workspace, next))
        if (workspace != m.workspaceId || current.selected !in keys) return
        if (current.current?.kind == TabKind.Draft && m.page != Page.NewChat) return
        val chosen = next.current
        if (chosen != null) {
            if (chosen.kind == TabKind.Agent && chosen.id !in m.agentsById) m.home()
            else switch(chosen)
        } else m.home()
        lastTab = null
    }
}
