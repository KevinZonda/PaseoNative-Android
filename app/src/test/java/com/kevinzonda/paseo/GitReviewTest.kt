package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.discardVersion
import com.kevinzonda.paseo.feature.files.ExplorerHistory
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.git.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GitReviewTest {
    private val scope = ReviewKey(WorkspaceKey("host", "w", "/project"), "agent", "uncommitted")
    private val writable = json("features" to json("checkoutDiscardChanges" to true))

    private fun hunk(start: Int, vararg rows: String) =
        json(
            "oldStart" to start, "newStart" to start + 2,
            "lines" to JSONArray(rows.map {
                val type = when (it.first()) {
                    '+' -> "add"
                    '-' -> "remove"
                    '@' -> "header"
                    else -> "context"
                }
                json("type" to type, "content" to if (type == "header") it else it.drop(1))
            }),
        )

    private val a = json("path" to "a.txt", "hunks" to JSONArray()
        .put(hunk(7, "@@ -7,3 +9,3 @@", " before", "-old", "+new", " after"))
        .put(hunk(30, "@@", "+  ")))
    private val b = json("path" to "src/b.kt", "hunks" to JSONArray()
        .put(hunk(1, " a", " b", " c", " d", " e", " f", " g", " h", " i")))

    @Test fun numberingResetsPerHunkAndHeadersNeverCount() {
        val lines = reviewHunks(a).flatten()
        assertEquals(listOf(null, 7, 8, null, 9, null, null), lines.map { it.old })
        assertEquals(listOf(null, 9, null, 10, 11, null, 32), lines.map { it.new })
        assertEquals(listOf(null, 9, 8, 10, 11, null, 32), lines.map { it.number })
        assertEquals("  ", lines.last().content)
        val draft = ReviewDraft()
        draft.save(lines.first(), "header")
        draft.save(lines[1], " ")
        assertTrue(draft.comments.isEmpty())
    }

    @Test fun multipleFilesAndBothSidesUseProtocolContexts() {
        val draft = ReviewDraft()
        val lines = reviewHunks(a).first()
        draft.save(lines[2], " removed ")
        draft.save(lines[3], "added")
        draft.save(reviewHunks(b).single()[4], "second file")
        val contexts = reviewContexts(listOf(a, b), draft.comments)
        val wire = scope.copy(mode = "base").attachment(draft.comments.values.toList(), contexts)
        assertEquals("application/paseo-review", wire.str("mimeType"))
        assertEquals("review", wire.str("type"))
        assertEquals("base", wire.str("mode"))
        assertEquals("/project", wire.str("cwd"))
        val comments = wire.rows("comments")
        assertEquals(listOf("a.txt", "a.txt", "src/b.kt"), comments.map { it.str("filePath") })
        assertEquals(listOf("old", "new", "new"), comments.map { it.str("side") })
        assertEquals(listOf(8, 10, 7), comments.map { it.getInt("lineNumber") })
        assertEquals("removed", comments[0].str("body"))
        val context = comments[0].obj("context")
        assertEquals("@@ -7,3 +9,3 @@", context.str("hunkHeader"))
        assertEquals(4, context.rows("lines").size)
        assertEquals(8, context.obj("targetLine").getInt("oldLineNumber"))
        assertTrue(context.obj("targetLine").get("newLineNumber") === Json.NULL)
        assertTrue(comments[1].obj("context").obj("targetLine").get("oldLineNumber") === Json.NULL)
        val around = comments.last().obj("context").rows("lines")
        assertEquals(listOf("b", "c", "d", "e", "f", "g", "h"), around.map { it.str("content") })
    }

    @Test fun changedOrMissingTargetsAndConcurrentEditsSurviveAcknowledgement() {
        val draft = ReviewDraft()
        val lines = reviewHunks(a).first()
        draft.save(lines[2], "first")
        draft.save(lines[3], "second")
        draft.save(reviewHunks(b).single()[0], "missing")
        val changed = Json(a.toString())
        changed.rows("hunks").first().rows("lines")[2].put("content", "different")
        val contexts = reviewContexts(listOf(changed), draft.comments)
        assertEquals(setOf(lines[3]), contexts.keys)
        val sent = draft.comments.values.filter { it.line in contexts }
        draft.save(lines[3], "edited")
        draft.remove(sent)
        assertEquals("edited", draft.comments[lines[3]]?.body)
        assertEquals(3, draft.comments.size)
        draft.remove(listOf(draft.comments.getValue(lines[3])))
        assertEquals(2, draft.comments.size)
    }

    @Test fun agentAndWorkspaceAreIsolated() {
        val history = ExplorerHistory()
        val draft = history.review(scope)
        assertSame(draft, history.review(scope))
        assertNotSame(draft, history.review(scope.copy(agent = "other")))
        assertNotSame(draft, history.review(scope.copy(mode = "base")))
        assertNotSame(draft, history.review(scope.copy(owner = scope.owner.copy(host = "other"))))
        assertNotSame(draft, history.review(scope.copy(owner = scope.owner.copy(workspace = "other"))))
        val agent = json("workspaceId" to "w", "id" to "agent")
        assertTrue(scope.matches(agent))
        assertFalse(scope.matches(agent.put("workspaceId", "other")))
        assertFalse(scope.matches(null))
        history.forget("host")
        assertNotSame(draft, history.review(scope))
    }

    @Test fun discardRequiresExplicitCapabilityLocalChangesAndWriteAccess() {
        assertNull(discardPaths(Json(), scope.mode, a))
        assertNull(discardPaths(writable, "base", a))
        assertNull(discardPaths(writable.put("permissions", JSONArray().put("workspace.read")), scope.mode, a))
        writable.put("permissions", JSONArray().put("workspace.write"))
        assertEquals(listOf("a.txt"), discardPaths(writable, scope.mode, a))
        for (path in listOf("", ".", "..", "../sibling", "/etc/x", "folder/", "C:/dir", "a\nb"))
            assertNull(discardPaths(writable, scope.mode, json("path" to path)))
    }

    @Test fun discardIncludesOnlySelectedFileAndRenameSourceAndRefusesChangedDiff() {
        val files = json("files" to JSONArray().put(a).put(b))
        val single = verifiedDiscard(writable, scope, a, files)
        assertEquals("/project", single.str("cwd"))
        assertEquals(listOf("a.txt"), single.values("paths"))
        a.put("oldPath", "old dir/a.txt")
        val rename = verifiedDiscard(writable, scope, a, files)
        assertEquals(listOf("a.txt", "old dir/a.txt"), rename.values("paths"))
        assertTrue(runCatching { verifiedDiscard(writable, scope, Json(a.toString()).put("isNew", true), files) }.isFailure)
        a.put("oldPath", "src/b.kt")
        assertTrue(runCatching { verifiedDiscard(writable, scope, a, files) }.isFailure)
        a.put("oldPath", "../other")
        assertNull(discardPaths(writable, scope.mode, a))
    }

    @Test fun incompleteAndOverlappingSnapshotsCannotAuthorizeDiscard() {
        val files = json("files" to JSONArray().put(a).put(b))
        fun refused() = assertTrue(
            runCatching { verifiedDiscard(writable, scope, a, files) }.isFailure
        )
        files.put("diffTooLarge", true)
        refused()
        files.put("diffTooLarge", false)
        b.put("path", "a.txt/nested")
        refused()
        b.put("path", "b").put("oldPath", "a.txt")
        refused()
        b.remove("oldPath")
        a.put("oldPath", false)
        refused()
    }

    @Test fun opaqueDiscardRequiresFreshRevisionEvenForIdenticalDiffMetadata() {
        val file = json("path" to "cover.png", "status" to "binary", "isNew" to true, "hunks" to JSONArray())
        val snapshot = json("files" to JSONArray().put(file))
        fun versions(id: String) = mapOf("cover.png" to discardVersion("cover.png",
            json("path" to "cover.png", "status" to "ready", "revision" to id)))
        val expected = versions("old")
        assertTrue(runCatching { verifiedDiscard(writable, scope, file, snapshot) }.isFailure)
        assertTrue(runCatching { verifiedDiscard(writable, scope, file, snapshot, expected, versions("new")) }.isFailure)
        assertTrue(runCatching { versions("") }.isFailure)
        assertEquals(listOf("cover.png"),
            verifiedDiscard(writable, scope, file, snapshot, expected, expected).values("paths"))
        snapshot.put("truncated", true)
        assertTrue(runCatching { verifiedDiscard(writable, scope, file, snapshot, expected, expected) }.isFailure)
    }

    @Test fun preflightRejectsChangedContextAndRetainsAllComments() {
        val draft = ReviewDraft()
        val target = reviewHunks(a).first()[3]
        val files = listOf(a, b)
        draft.save(target, "first", files)
        draft.save(reviewHunks(b).single()[4], "second", files)
        val displayed = reviewContexts(files, draft.comments)
        val sent = draft.comments.values.toList()
        val snapshot = json("files" to JSONArray(files))
        assertEquals(2, snapshot.verifiedContexts(sent, displayed)?.size)
        a.rows("hunks").first().rows("lines")[1].put("content", "changed nearby")
        assertEquals(target, reviewHunks(a).first()[3])
        assertNull(snapshot.verifiedContexts(sent, displayed))
        assertFalse(target in reviewContexts(files, draft.comments))
        assertEquals(2, draft.comments.size)
        draft.save(target, "confirmed again", files)
        assertTrue(target in reviewContexts(files, draft.comments))
    }

    @Test fun gitTextSurvivesReconnectButNeverCrossesBranchesOrHosts() {
        val history = ExplorerHistory()
        val owner = scope.owner
        val draft = history.gitDraft(owner, "main")
        draft.commit.message = "commit"
        draft.pr.title = "title"
        draft.pr.body = "body"
        draft.pr.base = "base"
        history.clearSnapshots(owner.host)
        assertEquals("commit", history.gitDraft(owner, "main").commit.message)
        assertEquals("body", history.gitDraft(owner, "main").pr.body)
        assertEquals("", history.gitDraft(owner, "feature").pr.title)
        assertEquals("", history.gitDraft(owner.copy(host = "other"), "main").commit.message)
        draft.pr.clear()
        assertEquals("", draft.pr.base)
        assertEquals("commit", draft.commit.message)
        history.forget(owner.host)
        assertNotSame(draft, history.gitDraft(owner, "main"))
    }
}
