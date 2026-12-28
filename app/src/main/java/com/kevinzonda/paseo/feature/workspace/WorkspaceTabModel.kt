package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import org.json.JSONArray

/** A key includes the content type. Agent and terminal ids may coincide. */
internal enum class TabKind {
    Agent,
    Draft,
    Terminal,
}

internal data class WorkspaceTab(
    val kind: TabKind,
    val id: String,
    val title: String = "",
    val draft: String = "",
) {
    val key
        get() = "${kind.name}/$id"

    fun encode() = json("kind" to kind.name, "id" to id, "title" to title, "draft" to draft)

    fun fields() = if (draft.isEmpty()) Json() else Json(draft)

    // Only defaults inherited by newDraft and empty text fields can be discarded automatically.
    // Preserve unknown fields so a newer draft format is safe on older clients.
    fun hasOnlyDraftDefaults(): Boolean {
        if (kind != TabKind.Draft || title.isNotBlank()) return false
        val data = fields()
        return data.keys().asSequence().all { key ->
            when (key) {
                "message", "provider", "preferredModel" -> true
                "prompt", "title" -> data.str(key).isBlank()
                else -> false
            }
        }
    }

    companion object {
        fun decode(obj: Json): WorkspaceTab? {
            val kind = TabKind.entries.find { it.name == obj.str("kind") } ?: return null
            val id = obj.id.takeIf { it.isNotBlank() } ?: return null
            return WorkspaceTab(kind, id, obj.str("title"), obj.str("draft"))
        }
    }
}

/** Preserve visual order on selection. Pick the right neighbour on close, then the left. */
internal data class WorkspaceGroup(
    val tabs: List<WorkspaceTab> = emptyList(),
    val selected: String = "",
) {
    val current
        get() = tabs.find { it.key == selected }

    fun select(tab: WorkspaceTab, replace: String = tab.key): WorkspaceGroup {
        val found = tabs.indexOfFirst { it.key == replace }
        val next = tabs.toMutableList()
        if (found >= 0) next[found] = tab else next.add(tab)
        return WorkspaceGroup(next.distinctBy { it.key }, tab.key)
    }

    fun close(keys: Set<String>): WorkspaceGroup {
        val left = tabs.filterNot { it.key in keys }
        val index = tabs.indexOfFirst { it.key == selected }.coerceAtLeast(0)
        val chosen = tabs.drop(index).firstOrNull { it.key !in keys } ?: left.lastOrNull()
        return WorkspaceGroup(left, chosen?.key.orEmpty())
    }

    fun terminalTitle(tab: WorkspaceTab): String {
        val matching = tabs.filter { it.kind == TabKind.Terminal && it.title == tab.title }
        val title = tab.title.ifBlank { ui("终端") }
        if (matching.size < 2) return title
        val short = title.substringAfterLast('/').substringAfterLast('\\')
        return short + " " + (matching.indexOfFirst { it.id == tab.id } + 1)
    }

    fun encode(workspace: String) =
        json(
            "workspace" to workspace,
            "selected" to selected,
            "tabs" to JSONArray(tabs.map { it.encode() }),
        )

    companion object {
        fun decode(row: Json): WorkspaceGroup {
            val items = row.rows("tabs").mapNotNull(WorkspaceTab::decode).distinctBy { it.key }
            val selected = row.str("selected")
            val active = items.find { it.key == selected } ?: items.firstOrNull()
            return WorkspaceGroup(items, active?.key.orEmpty())
        }
    }
}

/** One instance per host. Empty workspace is reserved for the new-project form. */
internal data class TabBook(
    val groups: Map<String, WorkspaceGroup> = emptyMap(),
    val lastWorkspace: String? = null,
) {
    operator fun get(workspace: String) = groups[workspace] ?: WorkspaceGroup()

    fun put(workspace: String, group: WorkspaceGroup): TabBook =
        copy(
            groups = if (group.tabs.isEmpty()) groups - workspace else groups + (workspace to group),
            lastWorkspace = lastWorkspace?.takeUnless { it == workspace && group.tabs.isEmpty() },
        )

    fun enter(workspace: String, tab: WorkspaceTab) =
        put(workspace, get(workspace).select(tab)).copy(lastWorkspace = workspace)

    fun replace(
        source: String,
        old: WorkspaceTab,
        destination: String,
        new: WorkspaceTab,
    ): TabBook {
        if (source == destination) return put(source, get(source).select(new, old.key))
        return put(source, get(source).close(setOf(old.key))).enter(destination, new)
    }

    fun encode() = JSONArray(groups.map {
        it.value.encode(it.key).apply { if (it.key == lastWorkspace) put("lastWorkspace", true) }
    }).toString()

    companion object {
        fun decode(data: String): TabBook {
            val rows = JSONArray(data).objects()
            return TabBook(
                rows.associate { it.str("workspace") to WorkspaceGroup.decode(it) },
                rows.firstOrNull { it.optBoolean("lastWorkspace") }?.str("workspace"),
            )
        }

        // Only migrate after a complete online directory fetch. Offline snapshots may be partial.
        fun migrate(keys: List<String>, agents: List<Json>): TabBook {
            val all = agents.associateBy { it.id }
            return keys.distinct().asReversed().fold(TabBook()) { book, id ->
                val agent = all[id] ?: return@fold book
                // Legacy tabs were most recent first. Keep that order as well as their selection.
                val space = agent.str("workspaceId")
                val tab = WorkspaceTab(TabKind.Agent, id)
                book.put(space, WorkspaceGroup(listOf(tab) + book[space].tabs, tab.key))
            }
        }
    }
}
