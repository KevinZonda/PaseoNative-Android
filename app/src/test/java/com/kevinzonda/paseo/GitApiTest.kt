package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.workspace.githubRepositories
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GitApiTest {
    @Test fun checkoutAndBaseBranchSuggestionsKeepDifferentRefModes() {
        val ordinary = branchSuggestionFields("/repo", " main ", exact = false, limit = 20)
        assertFalse(ordinary.has("refMode"))
        assertEquals("main", ordinary.str("query"))
        assertEquals(20, ordinary.getInt("limit"))
        val exact = branchSuggestionFields("/repo", "main", exact = true, limit = 40)
        assertEquals("/repo", exact.str("cwd"))
        assertEquals("exact", exact.str("refMode"))
        assertEquals(40, exact.getInt("limit"))
    }

    @Test fun historyPreservesCommitOrderingAndFileSelection() {
        val file = json("path" to "README.md", "additions" to 1)
        val commits = JSONArray().put(json("sha" to "newer", "shortSha" to "new",
            "subject" to "description", "authorName" to "Author", "files" to JSONArray().put(file)))
            .put(json("sha" to "older"))
        val entries = json("commits" to commits).gitHistory()
        assertEquals(listOf("newer", "older"), entries.map { it.sha })
        assertEquals(GitHistoryEntry("newer", "new", "description", "Author", listOf(file)), entries.first())
        assertTrue(entries.last().files.isEmpty())
    }

    @Test fun pullRequestAccessIsIndependentOfWhetherARequestAlreadyExists() {
        val disabled = json("authState" to "unauthenticated").pullRequestStatus()
        assertFalse(disabled.enabled)
        assertEquals("unauthenticated", disabled.authState)
        val reply = json("githubFeaturesEnabled" to true)
        assertTrue(reply.pullRequestStatus().enabled)
        assertNull(reply.pullRequestStatus().status)
        val pr = json("number" to 42)
        assertSame(pr, reply.put("status", pr).pullRequestStatus().status)
    }

    @Test fun restoreUsesHostIndexAndRetainsOriginalStashSnapshot() {
        val stashes = listOf(GitStash(4, "change", "main"))
        val restore = GitWrite.restore(stashes.single(), stashes)
        assertEquals("stash_pop_request", restore.type)
        assertEquals(4, restore.args.getInt("stashIndex"))
        assertSame(stashes, restore.stashes)
    }

    @Test fun repositorySearchKeepsOnlyUsableCloneSources() {
        val rows = JSONArray()
            .put(json("cloneUrl" to "https://user:password@example.com/u/repo"))
            .put(json("cloneUrl" to "https://example.com/u/repo.git", "nameWithOwner" to "u/repo",
                "description" to "Example", "visibility" to "public"))
        val repository = json("repositories" to rows).githubRepositories().single()
        assertEquals("repo", repository.source.folder)
        assertEquals("u/repo", repository.name)
        assertEquals("public  Example", repository.description)
    }
}
