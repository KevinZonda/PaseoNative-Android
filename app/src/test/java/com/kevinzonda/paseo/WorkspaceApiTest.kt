package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceApiTest {
    @Test fun labelsKeepServerIdentityAndDoNotMutateTheCatalog() {
        val row = json("id" to "l1", "name" to "Review", "color" to "sky")
        val existing = WorkspaceLabel(row)
        val unassign = existing.assignment("w", false)
        assertEquals("w", unassign.getString("workspaceId"))
        assertFalse(unassign.getBoolean("assigned"))
        assertEquals("l1", unassign.obj("label").getString("id"))
        assertFalse(row.has("assigned"))
        val create = WorkspaceLabel("New", "teal").assignment("w", true)
        assertTrue(create.getBoolean("assigned"))
        assertEquals("New", create.obj("label").getString("name"))
        assertEquals("teal", create.obj("label").getString("color"))
        assertFalse(create.obj("label").has("id"))
    }

    @Test fun setupRequiresAMatchingWorkspaceAndAnActualBoolean() {
        for (started in listOf(true, false)) {
            json("workspaceId" to "w", "started" to started).requireSetupResult("w")
        }
        for (reply in listOf(
            json("workspaceId" to "other", "started" to true),
            json("workspaceId" to "w", "started" to "true"),
            json("workspaceId" to "w"),
        )) assertThrows(IllegalStateException::class.java) { reply.requireSetupResult("w") }
    }

    @Test fun pullRequestSearchPairsEachWireMethodWithItsOwnKind() {
        val github = WorkspacePullRequestSearch("/repo", " test ", forge = false)
        assertEquals("github_search_request", github.method)
        assertEquals(listOf("github-pr"), github.fields.values("kinds"))
        val forge = WorkspacePullRequestSearch("/repo", " test ", forge = true)
        assertEquals("forge.search.request", forge.method)
        assertEquals(listOf("change_request"), forge.fields.values("kinds"))
        for (query in listOf(forge, github)) {
            assertEquals("/repo", query.fields.getString("cwd"))
            assertEquals("test", query.fields.getString("query"))
            assertEquals(20, query.fields.getInt("limit"))
        }
    }

    @Test fun pullRequestSearchIgnoresIssuesAndInvalidNumbersWithoutLosingAuthState() {
        val rows = JSONArray()
            .put(json("kind" to "issue", "number" to 12))
            .put(json("kind" to "change_request", "number" to 3))
            .put(json("kind" to "pr", "number" to 0))
            .put(json("kind" to "pr", "number" to 8))
        val parsed = WorkspacePullRequests(json("items" to rows, "authState" to "no_remote"))
        assertEquals(listOf(3, 8), parsed.matches.map { it.getInt("number") })
        assertEquals("no_remote", parsed.authState)
    }
}
