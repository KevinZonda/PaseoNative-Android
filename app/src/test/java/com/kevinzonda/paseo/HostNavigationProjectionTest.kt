package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.navigation.NavigationFilter
import org.junit.Assert.*
import org.junit.Test

class HostNavigationProjectionTest {
    private val host = Host("id", "Desk", Endpoint("ws://localhost:1"), "", "")
    private val spaces = listOf(json("id" to "a"), json("id" to "b"))
    private val one = json("id" to "1", "workspaceId" to "a", "title" to "build")
    private val two = json("id" to "2", "workspaceId" to "b", "title" to "test")
    private val agents = listOf(one, two)

    @Test fun reopeningAfterSearchReusesRowsAndTabSummariesOnlyWithinTheSameHostSession() {
        val session = HostSession(host)
        fun open(owner: HostSession, needle: String = "") =
            owner.navigationProjection.get(needle, NavigationFilter.All, emptySet(), false)
                .projects(spaces, agents)

        val first = open(session)
        val row = first.first().workspaces.single()
        val summary = row.summary(WorkspaceGroup(), "server")
        assertEquals(1, open(session, "build").size)
        val reopened = open(session)
        assertSame(first, reopened)
        assertSame(summary, reopened.first().workspaces.single().summary(WorkspaceGroup(), "server"))
        assertNotSame(first, open(HostSession(host)))
    }

    @Test fun changedDirectoryAndPendingArchivesAreAppliedOnReopen() {
        val cache = HostSession(host).navigationProjection
        fun open() = cache.get("", NavigationFilter.All, emptySet(), true)
        val first = open().projects(spaces, agents)
        val updated = listOf(one, json("id" to "2", "workspaceId" to "b", "status" to "running"))
        val next = open().projects(spaces, updated)
        assertSame(first.first().workspaces.single(), next.first().workspaces.single())
        assertNotSame(first.last().workspaces.single(), next.last().workspaces.single())
        assertEquals(1, open().counts!!.options().toMap()[NavigationFilter.Active])
        assertEquals(1, open().projects(spaces, updated, setOf("b")).size)
        assertEquals(0, open().counts!!.options().toMap()[NavigationFilter.Active])
        assertEquals(2, open().projects(spaces, updated).size)
        val renamed = listOf(json("id" to "a", "name" to "release"), spaces.last())
        assertEquals("release", open().projects(renamed, updated).first().name)
    }

    @Test fun filterCacheIndexAndTabletCountsInvalidateTheDirectory() {
        val cache = HostSession(host).navigationProjection
        fun open(filter: NavigationFilter, ids: Set<String>, split: Boolean = false) =
            cache.get("", filter, ids, split).also { it.projects(spaces, agents) }
        val phone = open(NavigationFilter.All, emptySet())
        assertNull(phone.counts)
        val tablet = open(NavigationFilter.All, emptySet(), split = true)
        assertEquals(0, tablet.counts!!.options().toMap()[NavigationFilter.Cached])
        val cached = open(NavigationFilter.All, setOf("1"), split = true)
        assertEquals(1, cached.counts!!.options().toMap()[NavigationFilter.Cached])
        val filtered = open(NavigationFilter.Cached, setOf("1"), split = true)
        assertSame(one, filtered.projects(spaces, agents).single().workspaces.single().agents.single())
        val changed = open(NavigationFilter.Cached, setOf("2"), split = true)
        assertSame(two, changed.projects(spaces, agents).single().workspaces.single().agents.single())
    }
}
