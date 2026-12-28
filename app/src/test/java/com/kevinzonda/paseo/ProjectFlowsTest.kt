package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ProjectConfigFailure
import com.kevinzonda.paseo.core.protocol.ProjectScripts
import com.kevinzonda.paseo.core.protocol.branchOptions
import com.kevinzonda.paseo.core.protocol.ensureProjectConfigResult
import com.kevinzonda.paseo.core.protocol.prSummary
import com.kevinzonda.paseo.feature.workspace.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProjectFlowsTest {
    private val w = json(
        "id" to "w1", "workspaceDirectory" to "/tree", "projectRootPath" to "/src",
        "projectId" to "p1", "projectKind" to "git",
    )
    private val info = json("features" to json(
        "workspaceMultiplicity" to true, "projectlessWorkspaces" to true,
        "worktreeRefActions" to true, "checkoutWorktreeList" to true, "forgeSearch" to true,
        "projectAdd" to true,
    ))
    private fun placement(mode: Placement, target: Json = Json(), server: Json = info) =
        DraftPlacement(w, json("placement" to target.put("mode", mode.name)), server)

    @Test fun capabilitiesAndPermissionsGateRestoredDrafts() {
        assertEquals("""{"kind":"managed_directory"}""", placement(Placement.Managed).source().toString())
        val unsupported = placement(Placement.Managed, server = Json())
        assertFalse(unsupported.ready)
        assertFalse(Placement.Checkout in unsupported.choices)
        assertFalse(Placement.Existing in unsupported.choices)
        assertTrue(Placement.PullRequest in unsupported.choices)
        val readOnly = Json(info.toString()).put("permissions", JSONArray().put("workspace.read"))
        assertFalse(placement(Placement.Current, server = readOnly).ready)
        assertFalse(placement(Placement.Managed, server = readOnly).ready)
        val directory = Json(w.toString()).put("projectKind", "directory")
        assertFalse(Placement.Branch in DraftPlacement(directory, Json(), info).choices)
    }

    @Test fun switchingProjectClearsAllCheckoutStateAndKeepsDraft() {
        val fields = json("prompt" to "keep", "worktree" to true, "base" to "old",
            "placement" to json("pr" to json("number" to 5)))
        fields.resetPlacement("", w.projectTarget())
        val p = DraftPlacement(null, fields, info)
        assertEquals("keep", fields.str("prompt"))
        assertEquals("", p.base)
        assertEquals("/src", p.source().str("path"))
        fields.resetPlacement("w1", null)
        assertEquals(Placement.Current, DraftPlacement(w, fields, info).mode)
    }

    @Test fun worktreeMustStillExistAndHaveSameBranch() {
        val response = Json("""{"worktrees":[{"path":"/src","containsCwd":true},
            {"path":"/wt","containsCwd":false,"branchName":"demo"}]}""")
        val p = placement(Placement.Existing, json("path" to "/wt", "treeBranch" to "demo"))
        p.checkWorktrees(response)
        val source = p.source()
        assertEquals("directory", source.str("kind"))
        assertEquals("/wt", source.str("path"))
        assertEquals("p1", source.str("projectId"))
        assertFalse(source.has("action"))
        assertThrows(IllegalStateException::class.java) { p.checkWorktrees(Json()) }
        response.otherWorktrees().single().put("branchName", "newer")
        assertThrows(IllegalStateException::class.java) { p.checkWorktrees(response) }
    }

    @Test fun branchCheckoutUsesLocalNameButNewBranchKeepsExactRef() {
        val result = Json("""{"branchDetails":[{"name":"test/1","hasRemote":true,"hasLocal":true}]}""")
        assertEquals(2, result.branchOptions(false).size)
        assertEquals(listOf("test/1"), result.branchOptions(true))
        val base = "refs/remotes/origin/test/1"
        val p = placement(Placement.Checkout, json("base" to base, "branch" to "ignored"))
        val source = p.source()
        assertEquals("checkout", source.str("action"))
        assertEquals("test/1", source.str("refName"))
        assertFalse(source.has("branchName"))
        assertThrows(IllegalStateException::class.java) {
            p.checkWorktrees(Json("""{"worktrees":[{"path":"/src","branchName":"test/1"}]}"""))
        }
        val branch = placement(Placement.Branch, json("base" to base, "branch" to "feature")).source()
        assertEquals(base, branch.str("refName"))
        assertEquals("feature", branch.str("branchName"))
        assertEquals("/src", branch.str("cwd"))
        fun key(s: Json) = workspaceCreationRequest("draft", "label", s).str("idempotencyKey")
        assertEquals(key(source), key(p.source()))
        assertNotEquals(key(source), key(branch))
    }

    @Test fun changeRequestsAreForgeScopedAndDoNotStoreBodies() {
        val pr = json("forge" to "gitlab", "projectPath" to "o/r", "number" to 42,
            "headRefName" to "feat", "body" to "skip").prSummary()
        assertFalse(pr.has("body"))
        val source = placement(Placement.PullRequest, json("pr" to pr)).source()
        assertFalse(source.has("githubPrNumber"))
        assertEquals("o/r", source.obj("checkoutSource").str("projectPath"))
        assertEquals("feat", source.str("refName"))
        pr.put("forge", "github")
        val branch = placement(Placement.BranchFromPr, json("pr" to pr, "branch" to "review")).source()
        assertEquals("branch-off", branch.str("action"))
        assertEquals(42, branch.getInt("githubPrNumber"))
        assertEquals("review", branch.str("branchName"))
    }

    @Test fun scriptsPreserveRevisionAndUnknownFieldsAcrossRename() {
        val config = Json("""{"worktree":{"setup":["a\nb","c"],"teardown":"stop","teardownTimeoutMs":5000},
            "metadataGeneration":{"test":true},"scripts":{"build":{"env":"keep","type":"service",
            "port":"auto","command":["a","b"]}}}""")
        val snapshot = json("repoRoot" to "/src", "config" to config, "ok" to true,
            "revision" to json("mtimeMs" to 123.5, "size" to 60))
        val before = ProjectScripts.from(config)
        val edited = before.entries.single().copy(name = "preview", command = "go\nrun", port = "4000")
        val request = before.copy(teardown = "", entries = listOf(edited)).writeRequest(snapshot)
        val next = request.obj("config")
        assertEquals(123.5, request.obj("expectedRevision").getDouble("mtimeMs"), 0.0)
        assertTrue(next.obj("metadataGeneration").getBoolean("test"))
        assertEquals(5000, next.obj("worktree").getInt("teardownTimeoutMs"))
        assertFalse(next.obj("worktree").has("teardown"))
        assertEquals(listOf("a\nb","c"), next.obj("worktree").values("setup"))
        assertTrue(config.obj("scripts").has("build"))
        val script = next.obj("scripts").obj("preview")
        assertEquals("keep", script.str("env"))
        assertEquals(4000, script.get("port"))
        assertEquals(listOf("go","run"), script.values("command"))
        assertNotNull(before.copy(entries = listOf(edited, edited)).problem)
    }

    @Test fun firstSaveSendsExplicitNullAndConflictsStayTyped() {
        val snapshot = json("repoRoot" to "/src", "ok" to true, "config" to Json.NULL, "revision" to Json.NULL)
        val draft = ProjectScripts.from(Json()).copy(setup = "one\ntwo")
        val body = draft.writeRequest(snapshot)
        assertSame(Json.NULL, body.get("expectedRevision"))
        assertEquals(listOf("one", "two"), body.obj("config").obj("worktree").values("setup"))
        val e = assertThrows(ProjectConfigFailure::class.java) {
            json("ok" to false, "error" to json("code" to "stale_project_config")).ensureProjectConfigResult()
        }
        assertEquals("stale_project_config", e.code)
    }
}
