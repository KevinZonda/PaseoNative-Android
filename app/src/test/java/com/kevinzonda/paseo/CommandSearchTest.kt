package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.archivedSessionQuery
import com.kevinzonda.paseo.core.protocol.archivedSessions
import com.kevinzonda.paseo.core.protocol.archivedWorkspaceQuery
import com.kevinzonda.paseo.navigation.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class CommandSearchTest {
    private val host = Host("one", "Desk", Endpoint("ws://localhost"), "", "")
    private val work = json("id" to "w", "name" to "Work", "branch" to "main",
        "projectDisplayName" to "Tools", "labels" to JSONArray().put("android"))
    private val chat = json("id" to "a", "workspaceId" to "w", "title" to "Fix drawer",
        "provider" to "Codex", "model" to "gpt")

    private fun matches(search: String, offline: Boolean = false, cached: Set<String> = emptySet()) =
        commandWorkspaces(host, listOf(work), listOf(chat), offline, cached, commandWords(search))

    @Test
    fun matchesAcrossFieldsAndPreservesAgentOnlyWhenNeeded() {
        assertNull(matches("Android tools main").single().agent)
        assertSame(chat, matches(" desk   Android drawer GPT ").single().agent)
        assertTrue(matches(" tools ignored ").isEmpty())
        assertEquals("w", matches("").single().workspace.id)
    }

    @Test
    fun matchingWorkspaceKeepsTitleHitsAheadOfWorkspaceAndSkipsUnrelatedChats() {
        val old = json("id" to "old", "workspaceId" to "w", "title" to "Tools")
        val related = json("id" to "related", "workspaceId" to "w", "title" to "Tools migration")
        val other = json("id" to "other", "workspaceId" to "w", "title" to "Other", "model" to "tools")
        val archived = json("id" to "archived", "workspaceId" to "w", "title" to "Tools", "archivedAt" to "now")
        val agents = listOf(chat, related, other, old, archived)
        val words = commandWords(" tools ")
        val rows = commandWorkspaces(host, listOf(work), agents, false, emptySet(), words)
        val (chats, spaces) = commandGroups(rows, words)
        assertEquals(listOf("old", "related"), chats.map { it.agent?.id })
        assertNull(spaces.single().agent)
        val offline = commandWorkspaces(host, listOf(work), agents, true, setOf("a", "old"), words)
        assertSame(old, offline.single().agent)
        val empty = commandWorkspaces(host, listOf(work), agents, false, emptySet(), emptyList())
        assertNull(empty.single().agent)
    }

    @Test
    fun identicalIdsOnOtherHostsDoNotLeak() {
        val other = host.copy(uid = "two", alias = "Lab")
        val words = commandWords("Lab drawer")
        assertTrue(matches("Lab drawer").isEmpty())
        val found = commandWorkspaces(other, listOf(work), listOf(chat), false, emptySet(), words)
        assertEquals(other, found.single().host)
        assertEquals("a", found.single().agent?.id)
    }

    @Test
    fun offlineWorkspaceOpensOnlyACachedChat() {
        assertTrue(matches("work", true).isEmpty())
        assertSame(chat, matches("work", true, setOf("a")).single().agent)
    }

    @Test
    fun actionsRequireTheirHostWorkspaceAndChat() {
        assertEquals(setOf(Page.Settings, Page.Hosts),
            centerActions(false, true, false).map { it.page }.toSet())
        assertFalse(centerActions(true, false, true).any { it.page == Page.Git || it.page == null })
        assertTrue(centerActions(true, true, false).any { it.page == null })
        assertFalse(centerActions(true, true, false).any { it.page == Page.Commands })
        assertTrue(centerActions(false, false, true).any { it.page == Page.Search })
    }

    @Test
    fun readOnlyHostDoesNotOfferNewSessionOrAdministration() {
        val info = json("permissions" to JSONArray().put("workspace.read"))
        val pages = centerActions(true, true, true, info).map { it.page }
        assertTrue(Page.Files in pages)
        assertFalse(Page.NewChat in pages)
        assertFalse(Page.Schedules in pages)
        assertFalse(Page.Plugins in pages)
    }

    @Test
    fun archivedSessionSearchNeverShowsActiveOrCrossWorkspaceRows() {
        val request = archivedSessionQuery("w", "foo", "cursor")
        assertEquals("cursor", request.obj("page").str("cursor"))
        val filter = request.obj("filter")
        assertTrue(filter.optBoolean("archivedOnly"))
        assertTrue(filter.optBoolean("excludeSubagents"))
        assertEquals("w", filter.str("workspaceId"))
        assertEquals("foo", request.str("search"))
        assertFalse(filter.has("query"))
        val rows = JSONArray().put(json("agent" to chat))
        for (id in listOf("w", "other")) {
            rows.put(json("agent" to json("id" to id, "workspaceId" to id, "archivedAt" to "now")))
        }
        assertEquals("w", archivedSessions(json("entries" to rows), "w").single().id)
    }

    @Test
    fun firstArchivePageOmitsBlankFiltersAndCursor() {
        val first = archivedWorkspaceQuery("", null)
        assertFalse(first.has("query"))
        assertFalse(first.has("before"))
        val before = json("workspaceId" to "w", "archivedAt" to "now")
        val next = archivedWorkspaceQuery("tool", before)
        assertSame(before, next.obj("before"))
        assertEquals("tool", next.str("query"))
    }
}
