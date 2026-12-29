package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Test

class NavigationProjectionTest {
    private val spaces = listOf(json("id" to "a", "name" to "main"), json("id" to "b", "name" to "dev"))

    private fun agent(id: String, space: String, status: String = "idle") =
        json("id" to id, "workspaceId" to space, "title" to id, "status" to status)

    @Test fun changingOneWorkspaceReusesTheOthersAndTheirSummaries() {
        val index = NavigationProjection("", NavigationFilter.All, emptySet(), countFilters = true)
        val keep = agent("keep", "b")
        val first = index.projects(spaces, listOf(keep, agent("edit", "a")))
        val untouched = first.last().workspaces.single()
        val summary = untouched.summary(WorkspaceGroup(), "server")
        val next = index.projects(spaces, listOf(agent("edit", "a", "running"), keep))
        assertNotSame(first.first().workspaces.single(), next.first().workspaces.single())
        assertSame(untouched, next.last().workspaces.single())
        assertSame(summary, next.last().workspaces.single().summary(WorkspaceGroup(), "server"))
        assertEquals(1, index.counts!!.options().toMap()[NavigationFilter.Active])
        assertNotSame(summary, untouched.summary(WorkspaceGroup(), "other"))
        val draft = WorkspaceGroup().select(WorkspaceTab(TabKind.Draft, "draft"))
        assertEquals(draft, untouched.summary(draft, "other").group)

        val moved = index.projects(spaces, listOf(agent("edit", "b"), keep))
        assertEquals(listOf(0, 2), moved.map { it.count })
        assertNotSame(untouched, moved.last().workspaces.single())
        assertEquals(0, index.counts!!.options().toMap()[NavigationFilter.Active])
        assertEquals(0, index.projects(spaces, listOf(keep), setOf("b")).sumOf { it.count })
        assertEquals(0, index.counts!!.options().toMap()[NavigationFilter.All])
    }

    @Test fun countsIncludeFilteredOutRowsAcrossHostsAndRespectSearchAndWorkspaceChanges() {
        val host = Host("a", "Desk", Endpoint("ws://localhost:1"), "", "")
        val first = HostSession(host).apply {
            spaces = this@NavigationProjectionTest.spaces
            agents = listOf(
                agent("one", "a", "running"), agent("two", "b", "waiting"),
                agent("three", "c").put("requiresAttention", true), agent("four", "a").put("internal", true),
            )
            cachedIds = setOf("one", "three")
        }
        val second = HostSession(host.copy(uid = "b", alias = "Laptop")).apply {
            agents = listOf(agent("one", "a", "running").put("attentionReason", "permission"))
        }
        val hosts = listOf(first, second)
        for (query in listOf("", "desk", "dev", "three", "one", "missing")) {
            val projections = hosts.map {
                NavigationProjection(it.navigationNeedle(query), NavigationFilter.Active, it.cachedIds, true)
            }
            for (background in listOf(false, true, false)) {
                first.spaces = if (background) listOf(json("id" to "a", "background" to true), spaces.last()) else spaces
                val total = NavigationCounts()
                hosts.forEachIndexed { i, owner ->
                    val rows = projections[i].projects(owner.spaces, owner.agents)
                    assertEquals(owner.projects(query, NavigationFilter.Active).sumOf { it.count }, rows.sumOf { it.count })
                    total.add(projections[i].counts!!)
                }
                assertEquals(navigationCounts(hosts, query), total.options())
            }
        }
    }

    @Test fun unknownWorkspacesKeepOrderOfFirstEligibleAgent() {
        val rows = listOf(agent("a", "x"), agent("b", "y", "running"), agent("c", "x", "running"))
        val index = NavigationProjection("", NavigationFilter.Active, emptySet(), true)
        val visible = index.projects(emptyList(), rows).single().workspaces.single().agents
        assertEquals(listOf("b", "c"), visible.map { it.id })
        assertEquals(3, index.counts!!.options().toMap()[NavigationFilter.All])
    }
}
