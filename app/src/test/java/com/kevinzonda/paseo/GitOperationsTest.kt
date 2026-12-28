package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.git.PrCheckState
import com.kevinzonda.paseo.feature.git.prCheckState
import com.kevinzonda.paseo.feature.git.reviewMessage
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GitOperationsTest {
    private val checkout = json(
        "isGit" to true, "currentBranch" to "feature", "isDirty" to false,
        "baseRefExact" to "refs/remotes/origin/main",
        "baseRefBranch" to json("branch" to "main", "remote" to "origin", "isCurrent" to false),
    )
    private val facts = json(
        "forge" to "github", "mergeStateStatus" to "CLEAN",
        "repository" to json("squashMergeAllowed" to true, "autoMergeAllowed" to true),
        "viewerCanEnableAutoMerge" to true,
    )
    private val pr = json(
        "number" to 42, "repoOwner" to "org", "repoName" to "repo",
        "url" to "https://example.com/org/repo/pull/42", "state" to "OPEN",
        "headRefName" to "feature", "baseRefName" to "main", "forgeSpecific" to facts,
    )

    @Test fun commitAndPrWritesKeepOnlyConfirmedFields() {
        val files = listOf(json("path" to "a.kt"))
        val commit = GitWrite.commit(files, "  first change  ")
        assertEquals("checkout_commit_request", commit.type)
        assertTrue(commit.commits)
        assertFalse(commit.createsPr)
        assertEquals(files, commit.commitFiles)
        assertEquals("first change", commit.args.getString("message"))
        assertTrue(commit.args.getBoolean("addAll"))

        val request = GitWrite.createPr("title", " ", " main ")
        assertEquals("checkout_pr_create_request", request.type)
        assertTrue(request.createsPr)
        assertFalse(request.commits)
        assertEquals("title", request.args.getString("title"))
        assertFalse(request.args.has("body"))
        assertEquals("main", request.args.getString("baseRef"))
        assertFalse(GitWrite.createPr("title", "body", " ").args.has("baseRef"))
    }

    @Test fun mergeKeepsExactBaseAndRequiresCleanTargetInBothDirections() {
        val base = checkout.gitBase()!!
        assertEquals("main", base.target)
        val into = base.merge(fromBase = false, squash = true)
        val from = base.merge(fromBase = true)
        assertEquals("checkout_merge_request", into.type)
        assertEquals("squash", into.args.str("strategy"))
        assertEquals("checkout_merge_from_base_request", from.type)
        assertFalse(from.args.has("strategy"))
        for (write in listOf(into, from)) {
            assertTrue(write.args.getBoolean("requireCleanTarget"))
            assertEquals("refs/remotes/origin/main", write.args.str("baseRef"))
        }
    }

    @Test fun rejectsWrongDirectionOrChangedSnapshot() {
        val updated = Json(checkout.toString())
        assertTrue(checkout.sameCheckout(updated))
        assertFalse(checkout.sameCheckout(updated.put("isDirty", true)))
        assertFalse(checkout.sameCheckout(updated.put("isDirty", false).put("currentBranch", "other")))
        checkout.obj("baseRefBranch").put("remote", "upstream")
        assertNull(checkout.gitBase()!!.target)
        checkout.obj("baseRefBranch").put("isCurrent", true)
        assertNull(checkout.gitBase())
        checkout.put("baseRefBranch", Json.NULL)
        assertNull(checkout.gitBase())
    }

    @Test fun commitRequiresTheSameFilesAndContentsEvenIfCheckoutStaysDirty() {
        val a = json("path" to "a.kt", "hunks" to JSONArray().put(json("content" to "a")))
        val b = json("path" to "b.kt", "oldPath" to "old.kt")
        fun diff(vararg files: Json) = json("files" to JSONArray(files.toList()))
        val preview = diff(a, b).commitFiles()!!
        assertTrue(diff(b, a).put("requestId", "another").matchesCommit(preview))
        assertFalse(diff(a, b, json("path" to "new.kt")).matchesCommit(preview))
        assertFalse(diff(a).matchesCommit(preview))
        assertFalse(diff(a, json("path" to "b.kt", "oldPath" to "other.kt")).matchesCommit(preview))
        val edited = json("path" to "a.kt", "hunks" to JSONArray().put(json("content" to "b")))
        assertFalse(diff(edited, b).matchesCommit(preview))
    }

    @Test fun commitRejectsIncompleteOrAmbiguousFileLists() {
        val file = json("path" to "f")
        val valid = json("files" to JSONArray().put(file))
        val preview = valid.commitFiles()!!
        for (invalid in listOf(
            Json(), json("files" to JSONArray()), json("files" to JSONArray().put(file).put(file)),
            json("files" to JSONArray().put(file).put(Json.NULL)),
            json("files" to JSONArray().put(json("path" to ""))),
            Json(valid.toString()).put("diffTooLarge", true),
            Json(valid.toString()).put("truncated", true),
            Json(valid.toString()).put("error", json("message" to "read failed")),
        )) assertFalse(invalid.matchesCommit(preview))
        assertFalse(json("files" to JSONArray()).matchesCommit(emptyList()))
    }

    @Test fun prChecksDistinguishForgeAndPipelineStates() {
        assertEquals(PrCheckState.Success, prCheckState("success"))
        assertEquals(PrCheckState.Failure, prCheckState("failure"))
        assertEquals(PrCheckState.Failure, prCheckState("failed"))
        assertEquals(PrCheckState.Running, prCheckState("IN_PROGRESS"))
        assertEquals(PrCheckState.Running, prCheckState("running"))
        assertEquals(PrCheckState.Waiting, prCheckState("pending"))
        assertEquals(PrCheckState.Canceled, prCheckState("cancelled"))
        assertEquals(PrCheckState.Skipped, prCheckState("skipped"))
        assertEquals(PrCheckState.Unknown, prCheckState("unrecognized"))
    }

    @Test fun reviewMessageUsesOnlyTheNumberOfCommentsBeingSent() {
        assertEquals("请处理附件中的 1 条代码审阅意见。", reviewMessage(1))
        assertEquals("请处理附件中的 2 条代码审阅意见。", reviewMessage(2))
        assertEquals("Please address the attached code review comment.", englishText(reviewMessage(1)))
        assertEquals("Please address the 2 attached code review comments.",
            formatUi(englishText("请处理附件中的 {0} 条代码审阅意见。"), 2))
    }

    @Test fun respectsPerActionRemoteFieldsAndLegacyOrigin() {
        checkout.put("hasRemote", true)
        assertEquals("origin", checkout.gitRemote("pull"))
        checkout.put("pullRemote", "upstream").put("pushRemote", Json.NULL)
        assertEquals("upstream", checkout.gitRemote("pull"))
        assertEquals("", checkout.gitRemote("push"))
    }

    @Test fun preservesNonContiguousStashIndexesAndDetectsChanges() {
        val entry = json("index" to 3, "message" to "some changes")
        val response = json("entries" to JSONArray().put(entry).put(json("message" to "x")))
        val stashes = response.gitStashes()
        assertEquals(listOf(GitStash(3, "some changes", "")), stashes)
        entry.put("index", 4)
        assertNotEquals(stashes, response.gitStashes())
    }

    @Test fun prMergeHonorsRepositoryPolicyAndRechecksIdentity() {
        val action = pr.prActions(checkout, Json()).single()
        assertEquals("checkout_pr_merge_request", action.type)
        val write = action.write(pr)
        assertEquals("squash", write.args.str("mergeMethod"))
        assertTrue(write.matchesPr(pr, checkout, Json()))
        assertFalse(write.matchesPr(Json(pr.toString()).put("number", 43), checkout, Json()))
        assertFalse(write.matchesPr(pr, checkout.put("isDirty", true), Json()))
        checkout.put("isDirty", false)
        assertFalse(write.matchesPr(pr.put("isDraft", true), checkout, Json()))
        pr.put("isDraft", false)
        facts.put("isMergeQueueEnabled", true)
        assertFalse(write.matchesPr(pr, checkout, Json()))
    }

    @Test fun gatedAutoMergeDoesNotSendAMethodWhenDisabling() {
        facts.put("mergeStateStatus", "BLOCKED")
        val features = Json()
        assertTrue(pr.prActions(checkout, features).isEmpty())
        features.put("checkoutGithubSetAutoMerge", true)
        assertEquals("checkout.github.set_auto_merge.request", pr.prActions(checkout, features).single().type)
        features.put("checkoutForgeSetAutoMerge", true)
        val write = pr.prActions(checkout, features).single().write(pr)
        assertEquals("checkout.forge.set_auto_merge.request", write.type)
        assertTrue(write.args.getBoolean("enabled"))
        assertTrue(write.matchesPr(pr, checkout, features))
        facts.put("autoMergeRequest", Json()).put("viewerCanDisableAutoMerge", true)
        assertFalse(write.matchesPr(pr, checkout, features))
        val disable = pr.prActions(checkout, features).single().write(pr)
        assertFalse(disable.args.getBoolean("enabled"))
        assertFalse(disable.args.has("mergeMethod"))
    }

    @Test fun timelineAndChecksSendOnlySupportedIdentifiers() {
        assertEquals(42, pr.prTimelineArgs("cwd")!!.getInt("prNumber"))
        val check = json("workflowRunId" to 231L)
        val features = json("githubCheckDetails" to true)
        assertNull(pr.prCheckArgs("cwd", check, features))
        check.put("checkRunId", 42L)
        val github = pr.prCheckArgs("cwd", check, features)!!
        assertEquals("checkout.github.get_check_details.request", github.first)
        assertEquals("org", github.second.str("repoOwner"))
        pr.put("forge", "gitlab").remove("repoName")
        assertNull(pr.prTimelineArgs("cwd"))
        assertNull(pr.prCheckArgs("cwd", check, features))
        features.put("forgeCheckDetails", true)
        check.remove("checkRunId")
        val gitlab = pr.prCheckArgs("cwd", check, features)!!
        assertEquals("checkout.forge.get_check_details.request", gitlab.first)
        assertFalse(gitlab.second.has("repoOwner"))
        assertEquals(42, gitlab.second.getInt("changeRequestNumber"))
    }
}
