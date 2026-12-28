package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.reviewCompare
import com.kevinzonda.paseo.feature.chat.sameBaseCheckout
import com.kevinzonda.paseo.feature.chat.validBaseChange
import com.kevinzonda.paseo.feature.files.ExplorerHistory
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.git.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GitBaseReviewTest {
    private val local = "refs/heads/main"
    private val remote = "refs/remotes/origin/main"

    @Test fun reviewUsesVerifiedComparisonAndKeepsOldHostFallbacks() {
        val status = json("baseRef" to "main")
        assertEquals("main", status.reviewBaseRef())
        status.put("baseRefExact", local)
        assertEquals(local, status.reviewBaseRef())
        status.put("comparisonBaseRef", remote)
        assertEquals(remote, status.reviewBaseRef())
        status.put("comparisonBaseRef", Json.NULL)
        assertNull(status.reviewBaseRef())
    }

    @Test fun onlyBaseDiffsSendAnExplicitComparisonRef() {
        assertEquals(remote, reviewCompare("base", remote).getString("baseRef"))
        assertFalse(reviewCompare("base", null).has("baseRef"))
        assertFalse(reviewCompare("base", "  ").has("baseRef"))
        assertFalse(reviewCompare("uncommitted", remote).has("baseRef"))
    }

    @Test fun changingBaseKeepsDraftsAndReviewAttachmentsSeparate() {
        val history = ExplorerHistory()
        val scope = ReviewKey(WorkspaceKey("host", "workspace", "/project"), "agent", "base", local)
        val line = ReviewLine("a.txt", "add", "added", null, 8)
        val draft = history.review(scope)
        draft.save(line, "note")
        assertTrue(history.review(scope.copy(baseRef = remote)).comments.isEmpty())
        assertSame(draft, history.review(scope))
        val attachment = scope.attachment(draft.comments.values.toList(), mapOf(line to json()))
        assertEquals(local, attachment.getString("baseRef"))
        assertTrue(scope.copy(mode = "uncommitted").attachment(emptyList(), emptyMap()).isNull("baseRef"))
    }

    @Test fun baseChangeRejectsLostOwnershipOrChangedComparison() {
        val checkout = json("isGit" to true, "isPaseoOwnedWorktree" to true, "baseRef" to "main",
            "currentBranch" to "feature", "comparisonBaseRef" to local)
        assertTrue(checkout.sameBaseCheckout(Json(checkout.toString())))
        assertFalse(checkout.sameBaseCheckout(Json(checkout.toString()).put("comparisonBaseRef", remote)))
        assertFalse(checkout.sameBaseCheckout(Json(checkout.toString()).put("isPaseoOwnedWorktree", false)))
    }

    @Test fun baseChangeRequiresMatchingWorktreeAndCurrentPermissions() {
        val features = json("workspaceBaseBranch" to true)
        val info = json("features" to features, "permissions" to JSONArray(listOf("workspace.read", "workspace.write")))
        val item = json("workspaceKind" to "worktree", "id" to "w", "workspaceDirectory" to "/project",
            "branch" to "feature", "baseBranch" to local)
        assertTrue(info.validBaseChange(item, Json(item.toString())))
        for ((field, value) in mapOf("workspaceKind" to "checkout", "id" to "other", "workspaceDirectory" to "/other",
            "branch" to "renamed", "baseBranch" to remote, "archivingAt" to "now", "archivedAt" to "now")) {
            assertFalse(field, info.validBaseChange(item, Json(item.toString()).put(field, value)))
        }
        assertFalse(json().validBaseChange(item, item))
        for (permission in listOf("workspace.read", "workspace.write", "hub.execute")) {
            assertFalse(info.put("permissions", JSONArray(listOf(permission))).validBaseChange(item, item))
        }
    }
}
