package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ProjectEvents
import com.kevinzonda.paseo.core.protocol.canObserveSetup
import com.kevinzonda.paseo.feature.workspace.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProjectUpdatesTest {
    @Test fun projectUpdatePreservesWorkspaceIdentityAndClearsOverrides() {
        val first = json("id" to "w", "projectId" to "p", "projectDisplayName" to "Old",
            "projectCustomName" to "Old", "projectCustomIconRevision" to "v1", "syncSeq" to 7,
            "cwd" to "/repo/worktree")
        val second = json("id" to "w2", "projectId" to "p")
        val other = json("id" to "other", "projectId" to "u")
        val project = json("projectId" to "p", "projectDisplayName" to "Repo", "syncSeq" to 12,
            "projectCustomName" to Json.NULL, "projectCustomIconRevision" to Json.NULL,
            "projectRootPath" to "/repo", "id" to "bogus", "cwd" to "/wrong")
        val payload = json("kind" to "upsert", "project" to project)
        val spaces = applyProjectUpdate(listOf(first, second, other), payload)
        assertEquals("Old", first.str("projectDisplayName"))
        assertEquals("w", spaces.first().id)
        assertEquals("/repo/worktree", spaces.first().str("cwd"))
        assertEquals(7, spaces.first().getInt("syncSeq"))
        assertTrue(spaces.first().isNull("projectCustomName"))
        assertTrue(spaces.first().isNull("projectCustomIconRevision"))
        assertEquals("Repo", spaces[1].str("projectDisplayName"))
        assertSame(other, spaces.last())
        val removed = json("kind" to "remove", "projectId" to "p")
        assertSame(spaces, applyProjectUpdate(spaces, removed))
        val socket = ProjectEvents()
        socket.changed(payload)
        socket.changed(removed)
        assertEquals(2, socket.revision)
    }

    @Test fun setupHintDistinguishesNoSetupFromLegacyWorktrees() {
        val workspace = json("workspaceKind" to "worktree")
        assertTrue(workspace.hasWorkspaceSetup())
        assertFalse(workspace.put("setupStatus", Json.NULL).hasWorkspaceSetup())
        assertTrue(workspace.put("setupStatus", "blocked").hasWorkspaceSetup())
        assertFalse(json("workspaceKind" to "directory").hasWorkspaceSetup())
    }

    @Test fun setupRequiresFeatureAndWritePermissionAndABlock() {
        val features = json("workspaceSetupObservation" to true, "workspaceSetupRun" to true)
        val info = json("features" to features)
        assertFalse(info.canObserveSetup())
        features.put("ownedSubscriptions", true)
        assertTrue(info.canObserveSetup())
        val blocked = json("status" to "blocked")
        assertTrue(info.canRunSetup(blocked))
        assertFalse(info.canRunSetup(null))
        assertFalse(info.canRunSetup(json("status" to "failed")))
        assertFalse(info.canRunSetup(json("status" to "running")))
        info.put("permissions", JSONArray().put("workspace.read"))
        assertFalse(info.canRunSetup(blocked))
        assertFalse(Json().canRunSetup(blocked))
    }

    @Test fun setupProgressIsScopedBufferedAndReleased() = runBlocking {
        val events = ProjectEvents()
        val received = mutableListOf<String>()
        val releases = mutableListOf<String>()
        fun update(id: String, sub: String, state: String) = json(
            "workspaceId" to id, "subscriptionId" to sub, "status" to state,
        )
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.observe("w", true, { type, fields ->
                assertEquals("workspace.setup.subscribe.request", type)
                assertEquals("w", fields.str("workspaceId"))
                events.progress(update("w", "current", "running"))
                events.progress(update("w", "old", "failed"))
                json("workspaceId" to "w", "subscriptionId" to "current",
                    "snapshot" to json("status" to "blocked"))
            }, { releases.add(it) }) { received.add(it?.str("status").orEmpty()) }
        }
        events.progress(update("other", "current", "failed"))
        events.progress(update("w", "old", "failed"))
        events.progress(update("w", "current", "completed"))
        yield()
        job.cancelAndJoin()
        assertEquals(listOf("blocked", "running", "completed"), received)
        assertEquals(listOf("current"), releases)
    }

    @Test fun closingDuringSubscribeStillReleasesWithoutRendering() = runBlocking {
        val events = ProjectEvents()
        val reply = CompletableDeferred<Json>()
        val releases = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.observe("w", true, { _, _ -> reply.await() }, { releases.add(it) }) { fail() }
        }
        job.cancel()
        reply.complete(json("workspaceId" to "w", "subscriptionId" to "late"))
        job.join()
        assertEquals(listOf("late"), releases)
    }

    @Test fun legacyStatusAcceptsUnownedProgressOnly() = runBlocking {
        val events = ProjectEvents()
        val received = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.observe("w", false, { type, _ ->
                assertEquals("workspace_setup_status_request", type)
                json("workspaceId" to "w", "snapshot" to Json.NULL)
            }, { fail() }) { received.add(it?.str("status").orEmpty()) }
        }
        events.progress(json("workspaceId" to "w", "status" to "failed", "subscriptionId" to "other"))
        events.progress(json("workspaceId" to "w", "status" to "blocked"))
        yield()
        job.cancelAndJoin()
        assertEquals(listOf("", "blocked"), received)
    }
}
