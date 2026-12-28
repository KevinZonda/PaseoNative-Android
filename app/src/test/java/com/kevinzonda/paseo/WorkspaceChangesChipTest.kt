package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.git.WorkspaceChangeSummary
import com.kevinzonda.paseo.feature.git.workspaceLineSummary
import org.junit.Assert.*
import org.junit.Test

class WorkspaceChangesChipTest {
    private fun workspace(added: Any, deleted: Any) =
        json("diffStat" to json("additions" to added, "deletions" to deleted))

    @Test
    fun workspaceTotalsDoNotDependOnDirtyOrAheadFlags() {
        val space = workspace(12, 3)
        val expected = WorkspaceChangeSummary(12, 3)
        assertEquals(expected, workspaceLineSummary(space))
        val git = json("isDirty" to false, "aheadOfOrigin" to 2, "aheadBehind" to json("ahead" to 1))
        space.put("gitRuntime", git)
        assertEquals(expected, workspaceLineSummary(space))
        git.put("isDirty", true)
        assertEquals(expected, workspaceLineSummary(space))
    }

    @Test
    fun oneSidedDiffKeepsBothCountsAndZeroDiffHides() {
        assertEquals(WorkspaceChangeSummary(3_000_000_000L, 0), workspaceLineSummary(workspace(3_000_000_000L, 0)))
        assertEquals(WorkspaceChangeSummary(0, 9), workspaceLineSummary(workspace(0, 9)))
        assertNull(workspaceLineSummary(workspace(0, 0)))
    }

    @Test
    fun missingOrMalformedStatsHideThePill() {
        assertNull(workspaceLineSummary(null))
        assertNull(workspaceLineSummary(json()))
        assertNull(workspaceLineSummary(json("diffStat" to json("additions" to 2))))
        assertNull(workspaceLineSummary(json("diffStat" to json("deletions" to 2))))
        for (bad in listOf(-1, "5", 0.5, false)) {
            assertNull(workspaceLineSummary(workspace(bad, 1)))
            assertNull(workspaceLineSummary(workspace(1, bad)))
        }
    }
}
