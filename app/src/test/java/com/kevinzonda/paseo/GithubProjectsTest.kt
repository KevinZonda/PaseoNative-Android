package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.requireExistingBranch
import com.kevinzonda.paseo.core.protocol.requireUnusedLocalBranch
import com.kevinzonda.paseo.feature.workspace.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GithubProjectsTest {
    private val info = json("features" to json(
        "workspaceMultiplicity" to true,
        "projectGithubClone" to true,
        "workspaceGithubRepositorySearch" to true,
    ))

    @Test fun searchAndCloneHaveSeparateFeatureAndPermissionGates() {
        assertTrue(info.canSearchGithubProjects())
        assertTrue(info.canCloneGithubProject())
        val permissions = JSONArray().put("workspace.read")
        info.put("permissions", permissions)
        assertTrue(info.canSearchGithubProjects())
        assertFalse(info.canCloneGithubProject())
        permissions.put("workspace.manage")
        info.obj("features").put("workspaceGithubRepositorySearch", false)
        assertFalse(info.canSearchGithubProjects())
        assertTrue(info.canCloneGithubProject())
        info.obj("features").put("projectGithubClone", false)
        assertFalse(info.canCloneGithubProject())
    }

    @Test fun shorthandRequiresAProtocolAndSendsParentNotCheckoutPath() {
        val source = cloneSource(" org/tool.git ")!!
        assertEquals("tool", source.folder)
        val parent = HostDirectory.parse("C:\\dev")!!
        assertEquals("https", source.request(parent).str("cloneProtocol"))
        val request = source.copy(protocol = "ssh").request(parent)
        assertEquals("org/tool.git", request.str("repo"))
        assertEquals("ssh", request.str("cloneProtocol"))
        assertEquals("C:\\dev", request.str("targetDirectory"))
        assertFalse(request.has("cwd"))
    }

    @Test fun fullRemoteUsesItsOwnTransportAndNeverGoesToSearch() {
        for (remote in listOf(
            "https://github.com/org/tool.git", "git@github.com:org/tool.git",
            "ssh://git@forge.test:2222/team/mobile/tool.git", "https://forge.test/team/tool/",
        )) {
            val source = cloneSource(remote)!!
            assertEquals("tool", source.folder)
            val request = source.request(HostDirectory.home)
            assertEquals(remote, request.str("repo"))
            assertFalse(request.has("cloneProtocol"))
            assertNull(githubSearchQuery(remote))
        }
        assertEquals("paseo", githubSearchQuery(" paseo "))
        assertEquals("", githubSearchQuery(""))
    }

    @Test fun rejectsCredentialsInvalidPathsAndUnsupportedTransports() {
        for (remote in listOf("https://token@github.com/org/repo", "ssh://user:pass@forge.test/org/repo",
            "https://forge.test/org/repo?token=x", "https://forge.test/org/%2e%2e",
            "git://github.com/org/tool", "file:///tmp/repo", "https://forge.test/")) {
            assertNull(remote, cloneSource(remote))
            assertNull(remote, githubSearchQuery(remote))
        }
        for (invalid in listOf("org/..", "org/.git", "org/../repo", "--flag/repo", "org/repo name"))
            assertNull(invalid, cloneSource(invalid))
    }

    @Test fun cloneResultBecomesAnExistingProjectAndKeepsThePrompt() {
        val response = json(
            "checkoutPath" to "/home/src/tool",
            "project" to json("projectId" to "p", "projectKind" to "git",
                "projectRootPath" to "/home/src/tool", "projectDisplayName" to "tool"),
        )
        val data = json("prompt" to "Review this", "branch" to "old").resetPlacement("", response.clonedProject())
        val p = DraftPlacement(null, data, info)
        assertTrue(p.ready)
        assertTrue(Placement.Branch in p.choices)
        assertEquals("Review this", data.str("prompt"))
        assertEquals("", p.branch)
        assertEquals("p", p.source().str("projectId"))
        assertEquals("/home/src/tool", p.source().str("path"))
        response.remove("project")
        assertThrows(IllegalStateException::class.java) { response.clonedProject() }
    }

    @Test fun branchValidationDistinguishesRemoteLocalAndMissing() {
        val missing = json("exists" to false, "isRemote" to false)
        assertThrows(IllegalStateException::class.java) { missing.requireExistingBranch("feature") }
        val remote = json("exists" to true, "resolvedRef" to "origin/feature", "isRemote" to true)
        val local = json("exists" to true, "resolvedRef" to "feature", "isRemote" to false)
        remote.requireExistingBranch("feature")
        local.requireExistingBranch("feature")
        remote.requireUnusedLocalBranch("feature")
        assertThrows(IllegalStateException::class.java) { local.requireUnusedLocalBranch("feature") }
        assertNotEquals(remote.branchHint("feature", true), local.branchHint("feature", true))
        assertTrue(remote.branchHint("feature", false).contains("origin/feature"))
        assertTrue(local.branchHint("refs/remotes/origin/feature", false).isEmpty())
    }
}
