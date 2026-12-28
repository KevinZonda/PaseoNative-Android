package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.provider.providerVector
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NavigationTest {
    private fun space(id: String, project: String = "", name: String = "", pin: String = "") =
        json(
            "id" to id,
            "projectId" to project,
            "name" to id,
            "projectDisplayName" to name,
            "pinnedAt" to pin,
        )

    private fun agent(id: String, work: String, status: String = "idle") =
        json(
            "id" to id,
            "title" to "Conversation $id",
            "workspaceId" to work,
            "status" to status,
            "provider" to "codex",
            "model" to "gpt-5",
        )

    private val work =
        listOf(
            space("empty"),
            space("main", "p", "安卓工具"),
            space("worktree", "p", "安卓工具", "2026-12-27"),
        )
    private val agents =
        listOf(agent("1", "main"), agent("2", "worktree", "running"), agent("3", "unknown"))

    @Test
    fun groupsProjectsAndUnknownAgentsWithoutDroppingEmptyWorkspaces() {
        val groups = navigationProjects(work, agents, emptySet(), "", NavigationFilter.All)
        assertEquals(listOf("安卓工具", "empty", "其他会话"), groups.map { it.name })
        assertEquals(listOf("worktree", "main"), groups.first().workspaces.map { it.workspace.id })
        assertEquals(2, groups.first().count)
        assertEquals(0, groups[1].count)
        assertEquals(1, groups[2].count)
    }

    @Test
    fun searchMatchesProjectsProvidersBranchesAndTitles() {
        fun count(q: String) =
            navigationProjects(work, agents, emptySet(), q, NavigationFilter.All).sumOf {
                it.count
            }
        assertEquals(2, count("安卓"))
        assertEquals(3, count("CodEx"))
        assertEquals(3, count("gpt-5"))
        assertEquals(1, count(" workTREE "))
        assertEquals(1, count("Conversation 3"))
        assertEquals(0, count("other"))
    }

    @Test
    fun sidebarCountsMatchRowsForEveryQueryAndFilter() {
        val first = HostSession(Host("a", "Desk", Endpoint("ws://localhost:1"), "", "")).apply {
            spaces = work
            agents = this@NavigationTest.agents + listOf(
                agent("4", "main", "waiting").put("requiresAttention", true),
                agent("5", "main").put("background", true),
                agent("6", "main").put("internal", true),
            )
            cachedIds = setOf("1", "3")
        }
        val second = HostSession(first.host.copy(uid = "b", alias = "Laptop")).apply {
            spaces = listOf(space("main").put("labels", JSONArray().put("priority")))
            agents = listOf(agent("1", "main").put("attentionReason", "permission"))
        }
        val hosts = listOf(first, second)
        for (query in listOf("", "missing", " LAPTOP ", "安卓", "priority", "Conversation 3", "Conversation 5", "GPt")) {
            val counts = navigationCounts(hosts, query).toMap()
            for (option in NavigationFilter.entries) {
                val expected = hosts.sumOf { owner -> owner.projects(query, option).sumOf { it.count } }
                assertEquals("$query $option", expected, counts.getValue(option))
            }
        }
    }

    @Test
    fun sidebarCountsKeepStatusExclusiveAndCountOverlappingForegroundFlags() {
        val host = HostSession(Host("a", "Desk", Endpoint("ws://localhost:1"), "", "")).apply {
            spaces = listOf(
                space("main"),
                space("hidden").put("internal", true),
                space("bg").put("background", true),
            )
            agents = listOf(
                agent("1", "main", "starting").put("requiresAttention", true),
                agent("2", "main", "initializing"),
                agent("3", "main", "running").put("attentionReason", "permission").put("requiresAttention", true),
                agent("4", "main", "waiting"),
                agent("5", "hidden", "running").put("requiresAttention", true),
                agent("6", "bg", "running").put("requiresAttention", true),
            )
            cachedIds = setOf("1", "3", "5", "6")
        }
        assertEquals(
            mapOf(
                NavigationFilter.All to 4, NavigationFilter.Active to 2, NavigationFilter.Approval to 1,
                NavigationFilter.Waiting to 1, NavigationFilter.Attention to 2, NavigationFilter.Cached to 2,
                NavigationFilter.Background to 1,
            ),
            navigationCounts(listOf(host)).toMap(),
        )
    }

    @Test
    fun offlineShortcutsFollowConnectivityAndCacheRatherThanZeroCounts() {
        val offline = HostSession(Host("a", "Desk", Endpoint("ws://localhost:1"), "", ""))
        val hosts = listOf(offline)
        val all = NavigationFilter.All
        val cached = NavigationFilter.Cached
        val approval = NavigationFilter.Approval
        assertEquals(listOf(all), navigationShortcuts(hosts, all))
        offline.cachedIds = setOf("1")
        assertEquals(listOf(all, cached), navigationShortcuts(hosts, all))
        assertEquals(listOf(all, cached, approval), navigationShortcuts(hosts, approval))
        val live = HostSession(offline.host.copy(uid = "b"))
        live.daemon = Daemon(live.host, { _, _ -> })
        try {
            assertEquals(listOf(all, NavigationFilter.Active, approval), navigationShortcuts(hosts + live, all))
        } finally {
            live.stop()
        }
    }

    @Test
    fun disconnectKeepsLastKnownStatusAndFiltersEvenWithoutMessageHistory() {
        val ask = agent("asking", "main", "running")
            .put("pendingPermissions", JSONArray().put(json("id" to "approve")))
        assertEquals("approval", navigationStatus(ask))
        assertFalse(NavigationFilter.Active.accepts(ask, emptySet()))
        assertTrue(NavigationFilter.Approval.accepts(ask, emptySet()))
        val active = navigationProjects(work, agents, emptySet(), "", NavigationFilter.Active)
        assertEquals("2", active.single().workspaces.single().agents.single().id)
        val cached =
            navigationProjects(work, agents, setOf("1"), "", NavigationFilter.Cached)
        assertEquals("1", cached.single().workspaces.single().agents.single().id)
    }

    @Test
    fun distinguishErrorsUnreadAndClosed() {
        val a = agent("x", "main").put("requiresAttention", true)
        assertEquals("unread", navigationStatus(a))
        assertEquals("error", navigationStatus(a.put("attentionReason", "error")))
        assertEquals("completed", navigationStatus(agent("x", "main", "closed")))
    }

    @Test
    fun subscriptionScopeMatchesAcrossBothListsAndOmitsUnknownFieldsOnOldHosts() {
        for (workspaces in listOf(false, true)) {
            val legacy = Json().apply { applyDirectoryScope(workspaces, Json()) }
            assertFalse(legacy.has("includeBackground"))
            assertEquals(!workspaces, legacy.has("scope"))
            for (flag in listOf("backgroundWorkspaces", "backgroundAgents")) {
                val info = json("features" to json(flag to true))
                val params = Json().apply { applyDirectoryScope(workspaces, info) }
                assertTrue(params.getBoolean("includeBackground"))
                assertFalse(params.has("includeInternal"))
                if (workspaces) assertFalse(params.has("scope"))
                else assertEquals("active", params.getString("scope"))
            }
        }
    }

    @Test
    fun waitingIsSeparateFromActiveAndApprovalAndDoesNotCountHeartbeats() {
        val workSummary = json("count" to 3)
        val a = agent("a", "main").put("backgroundWork", workSummary)
        assertEquals(3, a.waitingCount)
        workSummary.put("runningCount", 0)
        assertEquals("idle", navigationStatus(a))
        workSummary.put("runningCount", 2)
        assertEquals(2, a.waitingCount)
        a.put("waitingOn", 0)
        assertEquals("idle", navigationStatus(a))
        a.put("waitingOn", 4)
        assertEquals("waiting", navigationStatus(a))
        assertTrue(NavigationFilter.Waiting.accepts(a, emptySet()))
        assertFalse(NavigationFilter.Active.accepts(a, emptySet()))
        assertFalse(NavigationFilter.Approval.accepts(a, emptySet()))
        assertEquals("running", navigationStatus(a.put("status", "running")))
        a.put("requiresAttention", true)
        assertEquals("error", navigationStatus(a.put("attentionReason", "error")))
        assertEquals("approval", navigationStatus(a.put("attentionReason", "permission")))

        val w = space("main").put("status", "waiting")
        assertEquals(ui("等待中"), w.workspaceWaitingLabel())
        w.put("waitingOn", 4)
        assertEquals(ui("等待中 {0}", 4), w.workspaceWaitingLabel())
        assertNull(w.put("status", "done").put("waitingOn", 0).workspaceWaitingLabel())
    }

    @Test
    fun initialsAreWholeUnicodeCodePoints() {
        assertEquals("中", projectInitial("  中文名"))
        assertEquals("K", projectInitial("kevin"))
        assertEquals("🚀", projectInitial("🚀Demo"))
        assertEquals("?", projectInitial("   "))
    }

    @Test
    fun activeTabPreservesOrderAndArchivedIdsDisappear() {
        val previous = listOf("z", "2", "1", "1", "4")
        val available = listOf("1", "2", "3").map { json("id" to it, "workspaceId" to "w") }
        val book = TabBook.migrate(previous, available)
        val active = book.enter("w", WorkspaceTab(TabKind.Agent, "1"))["w"]
        assertEquals(listOf("2", "1"), active.tabs.map { it.id })
        assertEquals("1", active.current?.id)
        assertTrue(TabBook.migrate(previous, emptyList()).groups.isEmpty())
    }

    private fun quota(vararg windows: Json) =
        json(
            "sourceId" to "codex",
            "sourceLabel" to "Codex",
            "account" to json("label" to "Personal"),
            "report" to json("status" to "available", "windows" to JSONArray(windows.toList())),
        )

    @Test
    fun summaryUsesRealValuesAndHonorsSummaryFlag() {
        val q =
            quota(
                json("label" to "Daily", "remainingPct" to 39),
                json("label" to "Monthly", "usedPct" to 11.5, "summary" to true),
                json("label" to "No data"),
                json("label" to "Missing", "usedPct" to Json.NULL),
            )
        val item = navigationQuotas(listOf(q)).single()
        assertEquals(listOf(61, 12), item.labels.map { it.used })
        assertEquals("Monthly", item.summary.single().name)
        assertEquals("Personal", item.account)
    }

    @Test
    fun usageIconsResolveLocalSourceMarksEvenWhenHostIncludesSvg() {
        val sources = mapOf(
            "codex" to "Codex",
            "kimi" to "Kimi",
            "omp" to "OMP",
            "claude" to "Claude",
            "copilot" to "Copilot",
            "cursor" to "Cursor",
            "grok" to "Grok",
            "minimax" to "MiniMax",
            "opencode-go" to "OpenCode",
            "openrouter-host" to "OpenRouter",
            "zai" to "Z.ai",
            "custom" to null,
        )
        for ((id, mark) in sources) {
            val report = quota(json("usedPct" to 7))
                .put("sourceId", id)
                .put("sourceLabel", "Personal account")
                .put("icon", """<svg viewBox="0 0 24 24"><path d="M0 0H24"/></svg>""")
            val account = navigationQuotas(listOf(report)).single()
            assertEquals(id, account.provider)
            assertEquals(id, mark, providerVector(account.provider)?.name)
        }
    }

    @Test
    fun noInventedNumbersOrDisabledReports() {
        val hidden = quota(json("usedPct" to 0)).put("defaultEnabled", false)
        val failed = quota().put("report", json("status" to "error", "error" to "fetch failed"))
        assertTrue(
            navigationQuotas(listOf(hidden, failed, quota(json("remainingPct" to "40")))).isEmpty()
        )
    }

    @Test
    fun balanceNeedsValidLimit() {
        val entry = quota()
        entry
            .obj("report")
            .put(
                "balances",
                JSONArray()
                    .put(json("label" to "Credits", "limit" to 80, "remaining" to 20))
                    .put(json("label" to "Unlimited", "limit" to 0, "used" to 999)),
            )
        assertEquals(75, navigationQuotas(listOf(entry)).single().labels.single().used)
    }
}
