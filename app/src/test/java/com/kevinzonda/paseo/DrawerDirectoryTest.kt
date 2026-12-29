package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.NavigationProjection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DrawerDirectoryTest {
    private val owner = HostSession(Host("id", "Desk", Endpoint("ws://localhost:1"), "", "")).apply {
        info = json("serverId" to "desk")
        spaces = List(40) { json("id" to "w$it", "projectId" to "p$it") }
        agents = List(40) { json("id" to "a$it", "workspaceId" to "w$it") }
    }
    private val cache = owner.navigationProjection
    private val all = NavigationFilter.All

    @Test fun firstScreenReusesPreparedSummariesAndSkipsFoldedProjects() = runBlocking {
        val thread = Thread.currentThread()
        val visits = mutableListOf<String>()
        val tab = WorkspaceTab(TabKind.Agent, "a1")
        cache.prepare(owner, all, setOf("project/p0"), { true }) { id ->
            assertSame(thread, Thread.currentThread())
            visits.add(id)
            if (id == "w1") WorkspaceGroup(listOf(tab), tab.key) else WorkspaceGroup()
        }
        assertFalse("w0" in visits)
        assertTrue(visits.size in 1..16)
        val projects = cache.get("", all, emptySet(), false).projects(owner.spaces, owner.agents)
        val row = projects[1].workspaces.single()
        // An equal tab book is a cache hit. Changing selection or host must re-evaluate.
        val equal = WorkspaceGroup(listOf(tab.copy()), tab.key)
        assertSame(tab, row.summary(equal, "desk").group.current)
        assertNotSame(tab, row.summary(equal, "other").group.current)
        assertNull(row.summary(WorkspaceGroup(), "desk").group.current)
        cache.prepare(owner, all, emptySet(), { true }) { error("already prepared") }
    }

    @Test fun openingTheDrawerDuringPreparationKeepsItsLiveProjection() = runBlocking {
        var live: NavigationProjection? = null
        cache.prepare(owner, all, emptySet(), { true }) {
            if (live == null) live = cache.get("", all, emptySet(), false)
            WorkspaceGroup()
        }
        assertSame(live, cache.get("", all, emptySet(), false))
    }

    @Test fun directoryReplacementDiscardsTheInFlightSeed() = runBlocking {
        cache.prepare(owner, all, emptySet(), { true }) {
            owner.spaces = listOf(json("id" to "new"))
            WorkspaceGroup()
        }
        var retried = false
        cache.prepare(owner, all, emptySet(), { true }) {
            retried = true
            assertEquals("new", it)
            WorkspaceGroup()
        }
        assertTrue(retried)
    }
}
