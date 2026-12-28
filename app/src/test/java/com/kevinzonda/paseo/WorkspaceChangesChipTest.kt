package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.files.ExplorerChanges
import com.kevinzonda.paseo.feature.git.WorkspaceChangeSummary
import com.kevinzonda.paseo.feature.git.changeSummary
import com.kevinzonda.paseo.feature.git.workspaceLineSummary
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceChangesChipTest {
    private fun file(path: String, added: Int, deleted: Int) =
        json("path" to path, "additions" to added, "deletions" to deleted)

    @Test
    fun sharesTheDrawersUncommittedSnapshotIncludingRenamesAndBinaryFiles() {
        val feed = ExplorerChanges()
        val files = JSONArray()
            .put(file("a.kt", 3, 1))
            .put(file("b.kt", 2, 5).put("oldPath", "before.kt"))
            .put(file("image.png", 0, 0).put("status", "binary"))
            .put(file("a.kt", 3, 1))
        val update = json("subscriptionId" to "a", "files" to files)
        feed.start(update)
        assertEquals(WorkspaceChangeSummary(3, 5, 6), changeSummary(feed.files))
        feed.accept(update.put("diffTooLarge", true))
        assertNull(changeSummary(feed.files))
    }

    @Test
    fun missingOrIncompleteDataNeverBecomesZero() {
        assertNull(changeSummary(null))
        assertNull(changeSummary(emptyList()))
        assertNull(changeSummary(listOf(json("path" to "a.kt"))))
        assertNull(changeSummary(listOf(file("a.kt", -1, 0))))
        assertNull(changeSummary(listOf(file("a.kt", 1, 1), file("b.kt", 0, 0).put("status", "too_large"))))
    }

    @Test
    fun workspaceShortstatMustNotIncludeCommittedChanges() {
        val git = json("isDirty" to true, "aheadOfOrigin" to 0)
        val workspace = json("gitRuntime" to git, "diffStat" to json("additions" to 12, "deletions" to 3))
        assertNull(workspaceLineSummary(workspace))
        git.put("aheadBehind", json("ahead" to 0))
        assertEquals(WorkspaceChangeSummary(null, 12, 3), workspaceLineSummary(workspace))
        git.put("aheadOfOrigin", 1)
        assertNull(workspaceLineSummary(workspace))
        git.put("aheadOfOrigin", 0).put("aheadBehind", json("ahead" to 1))
        assertNull(workspaceLineSummary(workspace))
        git.put("aheadBehind", json("ahead" to 0)).put("isDirty", false)
        assertNull(workspaceLineSummary(workspace))
    }
}
