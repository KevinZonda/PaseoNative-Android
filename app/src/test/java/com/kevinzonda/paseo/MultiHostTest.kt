package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.foregroundAgents
import com.kevinzonda.paseo.feature.host.startupHosts
import com.kevinzonda.paseo.feature.host.withServerInfo
import com.kevinzonda.paseo.feature.notifications.AlertRoute
import com.kevinzonda.paseo.feature.notifications.AttentionFocus
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.navigation.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class MultiHostTest {
    private fun host(id: String) = Host(id, "Computer $id", Endpoint("ws://localhost:1"), "", "")
    private fun session(id: String) = HostSession(host(id)).apply {
        spaces = listOf(json("id" to "w", "projectId" to "p", "name" to "shared"))
        upsert(json("id" to "a", "workspaceId" to "w", "title" to "same"))
    }

    @Test fun sameProjectAndChatIdsDoNotCollide() {
        val a = session("first")
        val b = session("second")
        a.upsert(json("id" to "a", "workspaceId" to "w", "title" to "updated"))
        assertEquals(1, a.agents.size)
        assertEquals("same", b.findAgent("w", "a")?.title)
        assertNull(a.findAgent("other", "a"))
        a.removeWorkspace("w")
        assertTrue(a.agents.isEmpty())
        assertEquals("a", b.findAgent("w", "a")?.id)
        assertEquals("w", b.spaces.single().id)
    }

    @Test fun directorySnapshotsStayConsistentThroughMovesAndReplacements() {
        val owner = session("test")
        val old = owner.agents.single()
        val second = json("id" to "b", "workspaceId" to "w", "updatedAt" to "2")
        owner.agents = listOf(old, second)
        val original = owner.agentsById
        assertSame(original, owner.agentsById)
        val moved = json("id" to "a", "workspaceId" to "other", "updatedAt" to "2")
        owner.upsert(moved)
        assertEquals(listOf(moved, second), owner.agents)
        assertSame(old, original["a"])
        assertSame(moved, owner.findAgent("other", "a"))
        assertNull(owner.findAgent("w", "a"))
        assertSame(second, owner.agentsById["b"])
        owner.removeWorkspace("other")
        assertEquals(mapOf("b" to second), owner.agentsById)
        owner.agents = emptyList()
        assertTrue(owner.agentsById.isEmpty())
    }

    @Test fun removingOneSocketLeavesOtherJobsAndPendingEventsIntact() {
        val a = session("first")
        val b = session("second")
        val first = Job()
        val second = Job()
        a.loop = first
        b.loop = second
        b.directoryEvents.add("workspace_update" to json("id" to "w"))
        a.stop()
        assertTrue(first.isCancelled)
        assertTrue(second.isActive)
        assertEquals(1, b.directoryEvents.size)
        b.stop()
        assertTrue(second.isCancelled)
    }

    @Test fun resumedConnectionsAreUniqueAndPreserveSelection() {
        val a = host("a")
        val b = host("b")
        val c = host("c")
        val hosts = listOf(a, b, c, b)
        assertEquals(listOf(b), startupHosts(hosts, "b", null))
        assertEquals(listOf(b, a), startupHosts(hosts, "b", setOf("a", "b", "deleted")))
        assertTrue(startupHosts(hosts, null, emptySet()).isEmpty())
    }

    @Test fun foregroundWakesOnlyTheCurrentBackoff() = runBlocking {
        val a = session("first").apply { loop = Job() }
        val b = session("second").apply { loop = Job() }
        try {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { a.awaitRetry(16_000) }
            val other = async(start = CoroutineStart.UNDISPATCHED) { b.awaitRetry(16_000) }
            a.onForeground(this) { error("No socket during backoff") }
            assertTrue(withTimeout(1000) { waiting.await() })
            assertTrue(other.isActive)
            b.onForeground(this) { error("No socket during backoff") }
            assertTrue(withTimeout(1000) { other.await() })
            a.onForeground(this) { error("No probe during dial") }
            assertFalse(a.awaitRetry(5))
            a.stop()
            a.onForeground(this) { error("Inactive pairing") }
            assertNull(a.loop)
        } finally {
            a.stop()
            b.stop()
        }
    }

    @Test fun foregroundChecksAreSharedAndCancelledWhenHiddenOrReplaced() = runBlocking {
        val a = session("first").apply { loop = Job() }
        try {
            val current = Socket(a).client
            var checks = 0
            repeat(2) {
                a.onForeground(this) {
                    checks++
                    awaitCancellation()
                }
            }
            yield()
            assertEquals(1, checks)
            assertTrue(a.cancelForegroundCheck())
            yield()
            assertFalse(current.closed.isCompleted)
            a.onForeground(this) { true }
            yield()
            assertFalse(a.cancelForegroundCheck())
            assertFalse(current.closed.isCompleted)

            val result = CompletableDeferred<Boolean>()
            a.onForeground(this) { result.await() }
            yield()
            val replacement = Socket(a).client
            result.complete(false)
            yield()
            assertFalse(replacement.closed.isCompleted)
            assertFalse(current.closed.isCompleted)
            current.close()
        } finally {
            a.stop()
        }
    }

    @Test fun failedProbeAndRacingDisconnectBothBypassTheNextWaitOnce() = runBlocking {
        for (alreadyClosed in listOf(false, true)) {
            val a = session("first").apply { loop = Job() }
            try {
                val current = Socket(a).client
                if (alreadyClosed) current.close()
                a.onForeground(this) {
                    assertFalse(alreadyClosed)
                    false
                }
                yield()
                assertTrue(current.closed.isCompleted)
                assertTrue(a.cancelForegroundCheck())
                assertFalse(a.cancelForegroundCheck())
            } finally {
                a.stop()
            }
        }
    }

    @Test fun foregroundExpiresOnlyStaleAutomaticHandshakes() = runBlocking {
        val a = session("first").apply { loop = Job() }
        try {
            val pending = Socket(a, pending = true).client
            suspend fun tryWake() {
                a.onForeground(this@runBlocking) { error("Cannot probe an unpublished socket") }
                yield()
            }
            tryWake() // Pairing has no automatic dial clock.
            assertFalse(a.cancelForegroundCheck())
            a.automaticDialStarted = com.kevinzonda.paseo.feature.host.connectionClock()
            tryWake()
            assertFalse(a.cancelForegroundCheck())
            a.automaticDialStarted = a.automaticDialStarted!! - 3_001
            tryWake()
            assertTrue(a.cancelForegroundCheck())
            assertFalse(pending.expirePendingHandshake())
            pending.close()

            val syncing = Socket(a).client
            a.daemon = null // The network thread completed hello before the main thread resumed.
            tryWake()
            assertFalse(a.cancelForegroundCheck())
            assertFalse(syncing.closed.isCompleted)
        } finally {
            a.stop()
        }
    }

    @Test fun notificationSuppressionRequiresHostWorkspaceAndTargetKind() {
        val alert = AlertRoute("first", "w", "a", false)
        val focus = AttentionFocus(agent = "a")
        assertTrue(alert.isFocused("first", "w", focus))
        assertFalse(alert.isFocused("second", "w", focus))
        assertFalse(alert.isFocused("first", "other", focus))
        assertFalse(alert.isFocused("first", "w", AttentionFocus(terminal = "a")))
        assertNotEquals(alert.tag, alert.copy(host = "second").tag)
    }

    @Test fun directoryFiltersIncludeMatchingHostAndRespectItsOwnCache() {
        val a = session("first")
        val b = session("second")
        b.cachedIds = setOf("a")
        assertEquals(1, a.projects("first", NavigationFilter.All).single().count)
        assertTrue(b.projects("first", NavigationFilter.All).isEmpty())
        assertTrue(a.projects("", NavigationFilter.Cached).isEmpty())
        assertEquals(1, b.projects("", NavigationFilter.Cached).single().count)
    }

    @Test fun backgroundDirectoryStaysOutOfDefaultSearchCountsAndLegacyTabs() {
        val first = session("first")
        val second = session("second")
        val hosts = listOf(first, second)
        assertFalse(navigationCounts(hosts).toMap().containsKey(NavigationFilter.Background))
        val bg = json("id" to "b", "workspaceId" to "w", "title" to "hidden",
            "background" to true, "status" to "running", "requiresAttention" to true)
        first.upsert(bg)
        first.upsert(json("id" to "i", "workspaceId" to "w", "internal" to true, "background" to true))
        first.cachedIds = setOf("b")
        second.spaces = listOf(json("id" to "w", "background" to true))
        assertTrue(second.spaces.foregroundSpaces().isEmpty())
        assertTrue(second.foregroundAgents.isEmpty())
        assertTrue(first.projects("hidden", NavigationFilter.All).isEmpty())
        assertTrue(second.projects("", NavigationFilter.All).isEmpty())
        assertEquals("b", first.projects("hidden", NavigationFilter.Background)
            .single().workspaces.single().agents.single().id)
        assertEquals(1, second.projects("", NavigationFilter.Background).single().count)
        val counts = navigationCounts(hosts).toMap()
        assertEquals(1, counts[NavigationFilter.All])
        assertEquals(2, counts[NavigationFilter.Background])
        assertEquals(0, counts[NavigationFilter.Cached])
        assertEquals(0, counts[NavigationFilter.Active])
        assertEquals(0, counts[NavigationFilter.Attention])
        assertTrue(TabBook.migrate(listOf("b", "i"), first.foregroundAgents).groups.isEmpty())

        second.spaces = listOf(json("id" to "w"))
        second.upsert(json("id" to "a", "workspaceId" to "w", "waitingOn" to 3))
        assertEquals(1, second.foregroundAgents.size)
        assertEquals(1, navigationCounts(hosts).toMap()[NavigationFilter.Waiting])
        assertEquals(1, second.projects("", NavigationFilter.Waiting).single().count)
    }

    @Test fun scheduleAccessCheckedOnTheOwningHost() {
        assertTrue(allowsSchedules(Json()))
        assertTrue(allowsSchedules(json("permissions" to JSONArray().put("automation.manage"))))
        assertFalse(allowsSchedules(json("permissions" to JSONArray().put("workspace.read"))))
        assertFalse(allowsSchedules(json("permissions" to JSONArray())))
    }

    // Drive the real socket listener without connecting to any devices or requiring credentials.
    private class Socket(private val owner: HostSession, reject: Boolean = false, pending: Boolean = false) : WebSocket {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Json>()
        private val releases = Channel<String>(Channel.UNLIMITED)
        suspend fun nextRelease() = withTimeout(5000) { releases.receive() }
        val ids = mutableListOf<String>()
        val client = Daemon(owner.host, { _, payload -> ids.add(payload.str("agentId")) })
        init {
            owner.wire = client
            client.onOpen(this, Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build())
            if (reject) {
                client.onMessage(this, json("type" to "hello.rejected", "message" to "denied").toString())
            } else if (!pending) {
                receive("status", json("status" to "server_info", "serverId" to owner.host.uid))
                owner.daemon = client
            }
        }

        fun receive(type: String, data: Json) {
            client.onMessage(this, json("type" to "session",
                "message" to json("type" to type, "payload" to data)).toString())
        }

        override fun request() = Request.Builder().url(owner.host.endpoint.url).build()
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            val frame = Json(text)
            if (frame.str("type") == "hello") return frame.str("clientId") == owner.host.uid
            val msg = frame.obj("message")
            sent.add(msg)
            if (msg.str("type") == "subscription.release.request")
                releases.trySend(msg.getString("subscriptionId"))
            if (msg.str("type") == "session.events.set_subscription.request") {
                receive("session.events.set_subscription.response", json(
                    "requestId" to msg.str("requestId"), "subscriptionId" to "sub-${owner.host.uid}",
                ))
            }
            return true
        }
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {}
    }

    @Test fun rejectedRouteLeavesOriginalSocketAndDirectoryOnline() = runBlocking {
        val live = session("first")
        val original = live.host
        val active = Socket(live)
        val route = original.copy(endpoint = Endpoint("ws://localhost:2"))
        val trial = live.testRoute(route)
        val attempted = Socket(trial, reject = true)
        try {
            assertTrue(withTimeout(5000) { attempted.client.closed.await() } is Refused)
            assertFalse(live.acceptsCandidate(trial, original))
            live.releaseCandidate(trial)
            assertSame(active.client, live.daemon)
            assertSame(active.client, live.wire)
            assertEquals(original, live.host)
            assertEquals("same", live.findAgent("w", "a")?.title)
            active.client.subscribeSession()
            assertFalse(active.client.closed.isCompleted)
        } finally {
            trial.stop()
            live.stop()
        }
    }

    @Test fun cancellingRouteEditorRetiresOnlyItsPendingSocket() {
        val live = session("first")
        val active = Socket(live)
        val trial = live.testRoute(live.host.copy(endpoint = Endpoint("ws://localhost:2")))
        val checking = live.PendingRoute(trial)
        val verifying = Socket(trial)
        val job = Job()
        trial.loop = job
        try {
            assertEquals(trial.host.endpoint, checking.endpoint)
            assertTrue(live.acceptsCandidate(trial, live.host))
            checking.cancel()
            assertNull(checking.endpoint)
            assertTrue(job.isCancelled)
            assertTrue(verifying.client.closed.isCompleted)
            assertFalse(live.acceptsCandidate(trial, live.host))
            assertSame(active.client, live.daemon)
            assertFalse(active.client.closed.isCompleted)
        } finally {
            live.stop()
        }
    }

    @Test fun explicitDialRestartsAutomaticFallbackButKeepsAnOnlineConnection() {
        val live = session("first")
        live.loop = Job()
        try {
            assertTrue(live.canReuseLoop(live.host, explicit = false))
            assertFalse(live.canReuseLoop(live.host, explicit = true))
            Socket(live)
            assertTrue(live.canReuseLoop(live.host, explicit = true))
        } finally {
            live.stop()
        }
    }

    @Test fun labelEditsReuseTheSocketAndPreserveTheReportedName() {
        val live = session("first")
        val active = Socket(live)
        live.loop = Job()
        live.host = active.client.host
        try {
            val info = json("status" to "server_info", "serverId" to "first", "hostname" to "Studio")
            val renamed = live.host.copy(alias = "Desk")
            active.receive("status", info)
            live.host = live.host.withServerInfo(info)
            assertTrue(live.canReuseLoop(renamed, explicit = true))
            live.applyAlias(renamed)
            assertSame(active.client, live.daemon)
            assertEquals("Desk", active.client.host.name)
            assertEquals(live.host, active.client.host)
            live.applyAlias(live.host.copy(alias = ""))
            assertEquals("Studio", active.client.host.name)
            assertEquals(live.host, active.client.host)
            val edited = live.host.copy(endpoint = live.host.endpoint.copy(password = "new"))
            assertFalse(live.canReuseLoop(edited, explicit = true))
            assertThrows(IllegalArgumentException::class.java) { live.applyAlias(edited) }
        } finally {
            live.stop()
        }
    }

    @Test fun liveHostnameUpdatesDoNotInvalidateATrialOrOverrideItsVerifiedName() {
        val live = session("first")
        live.host = Socket(live).client.host
        val original = live.host
        val trial = live.testRoute(original.copy(endpoint = original.endpoint.copy(url = "ws://localhost:2")))
        val attempted = Socket(trial)
        try {
            live.host = original.copy(hostname = "Latest")
            assertTrue(live.acceptsCandidate(trial, original))
            assertEquals("Latest", attempted.client.updateLabels(cachedHostname = live.host.hostname).hostname)
            attempted.receive("status", json("status" to "server_info", "serverId" to "first", "hostname" to "New"))
            assertEquals("New", attempted.client.updateLabels(cachedHostname = live.host.hostname).hostname)
            live.host = live.host.copy(endpoint = live.host.endpoint.copy(password = "new"))
            assertFalse(live.acceptsCandidate(trial, original))
        } finally {
            live.stop()
        }
    }

    @Test fun disconnectCancelsBothPendingValidationAndLiveSession() {
        val live = session("first")
        val active = Socket(live)
        val trial = live.testRoute(live.host.copy(endpoint = Endpoint("ws://localhost:2")))
        val verifying = Socket(trial)
        live.stop()
        assertTrue(active.client.closed.isCompleted)
        assertTrue(verifying.client.closed.isCompleted)
        assertFalse(live.acceptsCandidate(trial, live.host))
    }

    @Test fun onlyCurrentCandidateCanTakeOverAndSurviveRetiringTheOldSocket() {
        val live = session("first")
        val active = Socket(live)
        val original = live.host
        val target = original.copy(endpoint = Endpoint("ws://localhost:2"))
        val previous = live.testRoute(target)
        val oldEditor = live.PendingRoute(previous)
        val obsolete = Socket(previous)
        val trial = live.testRoute(target)
        val editor = live.PendingRoute(trial)
        val connected = Socket(trial)
        try {
            assertTrue(obsolete.client.closed.isCompleted)
            oldEditor.cancel()
            live.releaseCandidate(previous)
            assertTrue(live.acceptsCandidate(trial, original))
            assertFalse(live.acceptsCandidate(previous, original))
            live.host = original.copy(alias = "renamed")
            assertFalse(live.acceptsCandidate(trial, original))
            live.releaseCandidate(trial)
            editor.cancel()
            assertNull(editor.endpoint)
            live.stop()
            assertTrue(active.client.closed.isCompleted)
            assertFalse(connected.client.closed.isCompleted)
        } finally {
            trial.stop()
            live.stop()
        }
    }

    @Test fun independentSocketsAndSubscriptionLifetimes() = runBlocking {
        val a = session("first")
        val b = session("second")
        val first = Socket(a)
        val second = Socket(b)
        try {
            for (socket in listOf(first, second)) {
                socket.client.subscribeSession()
                socket.client.subscribeAttention(true)
                socket.client.subscribeAttention(true)
                assertEquals(listOf(false, true), socket.sent.map { it.getBoolean("notifications") })
            }
            first.client.release("foreground")
            assertEquals("foreground", first.nextRelease())
            assertEquals(2, second.sent.size)
            a.stop()
            assertTrue(first.client.closed.isCompleted)
            assertFalse(second.client.closed.isCompleted)
            first.receive("agent_attention_required", json("agentId" to "a"))
            second.receive("agent_attention_required", json("agentId" to "a"))
            assertTrue(first.ids.isEmpty())
            assertEquals(listOf("a"), second.ids)
            second.client.release("sub-second")
            assertEquals("sub-second", second.nextRelease())
            val restored = Socket(a)
            restored.client.subscribeSession()
            restored.client.subscribeAttention(true)
            assertEquals(2, restored.sent.size)
            assertFalse(second.client.closed.isCompleted)
        } finally {
            a.stop()
            b.stop()
        }
    }
}
