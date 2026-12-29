package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.files.ExplorerChanges
import com.kevinzonda.paseo.feature.files.ExplorerTab
import com.kevinzonda.paseo.feature.files.diffTarget
import com.kevinzonda.paseo.navigation.diffBadge
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ExplorerDiffDemandTest {
    private fun response(id: String) = json(
        "subscriptionId" to id, "files" to JSONArray().put(json("path" to "$id.kt")),
    )

    @Test fun onlyActiveChangesNeedsCheckoutData() {
        assertNull(ExplorerTab.Files.diffTarget("/repo", true))
        assertNull(ExplorerTab.Changes.diffTarget("/repo", false))
        assertNull(ExplorerTab.Changes.diffTarget(" ", true))
        assertEquals("/repo", ExplorerTab.Changes.diffTarget("/repo", true))
    }

    @Test fun fileTabUsesOnlyWorkspaceDirtyBitEvenWithCachedFiles() {
        val changes = ExplorerChanges().apply { start(response("live")) }
        val dirty = json("gitRuntime" to json("isDirty" to true))
        val clean = json("gitRuntime" to json("isDirty" to false), "diffStat" to json("additions" to 20))
        assertEquals(" •", ExplorerTab.Files.diffBadge(dirty, changes))
        assertEquals("", ExplorerTab.Files.diffBadge(clean, changes))
        assertEquals("", ExplorerTab.Files.diffBadge(null, changes))
        assertEquals("", ExplorerTab.Files.diffBadge(json("gitRuntime" to json()), changes))
        assertEquals(" 1", ExplorerTab.Changes.diffBadge(null, changes))
        assertEquals("", ExplorerTab.Changes.diffBadge(dirty, ExplorerChanges(changes)))
    }

    @Test fun leavingChangesReleasesSubscriptionButKeepsReadOnlySnapshot() = runBlocking {
        val changes = ExplorerChanges()
        val released = mutableListOf<String>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            changes.observe({ response("current") }, { released.add(it) })
        }
        assertTrue(changes.fresh)
        val files = checkNotNull(changes.files)
        watch.cancelAndJoin()
        assertEquals(listOf("current"), released)
        assertFalse(changes.fresh)
        assertSame(files, changes.files)
        val replacement = ExplorerChanges(changes)
        replacement.start(response("next"))
        assertTrue(replacement.fresh)
        assertEquals("next.kt", replacement.files!!.single().getString("path"))
    }

    @Test fun leavingDuringSubscribeReleasesLateIdWithoutOverwritingCache() = runBlocking {
        val cached = ExplorerChanges().apply { start(response("old")) }
        val changes = ExplorerChanges(cached)
        val initial = CompletableDeferred<Json>()
        val released = mutableListOf<String>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            changes.observe({ initial.await() }, { released.add(it) })
        }
        watch.cancel()
        initial.complete(response("late"))
        watch.join()
        assertEquals(listOf("late"), released)
        assertFalse(changes.fresh)
        assertSame(cached.files, changes.files)
    }
}
