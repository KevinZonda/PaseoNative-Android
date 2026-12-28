package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.feature.workspace.DraftPlacement
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import org.junit.Assert.*
import org.junit.Test

class NewChatTest {
    @Test fun firstMessageCanContainOnlyAnAttachment() {
        val files = mutableListOf<PendingFile>()
        assertFalse(hasComposerInput(" \n", files))
        assertTrue(hasComposerInput("hello", files))
        files.add(PendingFile.Photo("photo.png", "image/png", "AA=="))
        assertTrue(hasComposerInput("", files))
        files.clear()
        assertFalse(hasComposerInput("", files))
        files.add(PendingFile.Document("hello.txt", "text/plain", "test", byteArrayOf()))
        assertTrue(hasComposerInput("  ", files))
    }

    @Test fun typingKeepsTheCurrentModelWorktreeAndMessageIdentity() {
        val tab = WorkspaceTab(TabKind.Draft, "draft", draft = json(
            "model" to "sonnet", "thinking" to "medium", "message" to "first",
            "placement" to json("mode" to "Branch", "branch" to "feature"),
        ).toString())
        val typed = tab.updatedFields("prompt", "hello")
        assertEquals("hello", typed.str("prompt"))
        assertEquals("first", typed.str("message"))
        assertEquals("feature", typed.obj("placement").str("branch"))
        assertEquals("sonnet", typed.str("model"))
        assertEquals("medium", typed.str("thinking"))
        val changed = tab.copy(draft = typed.toString()).updatedFields("model", "opus")
        assertFalse(changed.has("thinking"))
        assertEquals("hello", changed.str("prompt"))
    }

    @Test fun chipsDescribeTheTargetWithoutAssumingEveryDraftHasARepository() {
        val info = json("features" to json("workspaceMultiplicity" to true,
            "projectlessWorkspaces" to true))
        val missing = DraftPlacement(null, Json(), info)
        assertTrue(missing.projectLabel().isEmpty())
        assertNull(missing.branchLabel())
        assertFalse(missing.ready)
        val managed = DraftPlacement(null, json("placement" to json("mode" to "Managed")), info)
        assertTrue(managed.ready)
        assertEquals("无项目", managed.projectLabel())
        assertNull(managed.branchLabel())
        val space = json("title" to "App", "projectId" to "project", "projectKind" to "git",
            "projectRootPath" to "/repo", "workspaceDirectory" to "/repo", "branch" to "main")
        val current = DraftPlacement(space, Json(), info)
        assertEquals("App", current.projectLabel())
        assertEquals("main", current.branchLabel())
        val branch = DraftPlacement(space,
            json("placement" to json("mode" to "Branch", "branch" to "fix", "base" to "main")), info)
        assertTrue(branch.ready)
        assertEquals("fix", branch.branchLabel())
    }
}
