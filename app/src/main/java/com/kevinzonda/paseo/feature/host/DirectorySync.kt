package com.kevinzonda.paseo.feature.host

import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.applyDirectoryScope
import com.kevinzonda.paseo.navigation.foregroundSpaces
import org.json.JSONArray

internal class DirectorySync(private val model: PaseoModel) {
    suspend fun refresh(c: Daemon = model.client(), subscribe: Boolean = false) {
        val owner = model.pool[c.host.uid]?.takeIf { it.wire === c } ?: return
        val serial = ++owner.refreshSerial
        owner.refreshing = true
        try {
            val work = fetchPages(c, true, subscribe, owner.info)
            val list = fetchPages(c, false, subscribe, owner.info)
            if (c !== owner.wire || serial != owner.refreshSerial) return
            owner.spaces = work
            owner.agents = list
            model.reconcileDirectory(owner)
        } finally {
            if (c === owner.wire && serial == owner.refreshSerial) {
                owner.refreshing = false
                val pending = owner.directoryEvents.toList()
                owner.directoryEvents.clear()
                pending.forEach { (type, p) -> model.onEvent(owner, type, p) }
                if (model.selected === owner) reconcileSelection(c)
                if (owner.daemon === c) model.saveDirectory(owner)
            }
        }
    }

    private fun reconcileSelection(c: Daemon) {
        if (model.agentId.isNotBlank()) {
            val current = model.agent
            if (current == null) model.home()
            else if (model.workspaceId != current.str("workspaceId")) {
                model.workspaceId = current.str("workspaceId")
                model.tabs.agent(current)
                if (model.daemon === c) model.watch(model.agentId)
            }
        } else if (model.space == null && model.page != Page.NewChat && model.page != Page.Terminal)
            model.workspaceId = model.spaces.foregroundSpaces().firstOrNull()?.id.orEmpty()
    }

    suspend fun fetchPages(c: Daemon, work: Boolean, subscribe: Boolean, info: Json): List<Json> {
        val set = linkedMapOf<String, Json>()
        var cursor: String? = null
        do {
            val params =
                json(
                    "page" to json("limit" to 200, "cursor" to cursor),
                    "sort" to
                        JSONArray()
                            .put(
                                json(
                                    "key" to if (work) "activity_at" else "updated_at",
                                    "direction" to "desc",
                                )
                            ),
                )
            params.applyDirectoryScope(work, info)
            if (subscribe && cursor == null) params.put("subscribe", Json())
            val page =
                c.rpc(if (work) "fetch_workspaces_request" else "fetch_agents_request", params)
            val before = set.size
            page.rows("entries").forEach { row ->
                val value = if (work) row else row.obj("agent")
                if (value.id.isNotEmpty()) set[value.id] = value
            }
            cursor =
                page.obj("pageInfo").str("nextCursor").takeIf {
                    it.isNotEmpty() && set.size > before
                }
        } while (cursor != null)
        return set.values.toList()
    }
}
