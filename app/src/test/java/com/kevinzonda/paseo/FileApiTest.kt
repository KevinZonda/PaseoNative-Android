package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.WorkspacePathSuggestion
import com.kevinzonda.paseo.core.protocol.WorkspaceWriteConflict
import com.kevinzonda.paseo.core.protocol.ensureWorkspaceWrite
import com.kevinzonda.paseo.core.protocol.workspaceFileSnapshot
import com.kevinzonda.paseo.core.protocol.workspacePathSuggestions
import com.kevinzonda.paseo.core.protocol.workspaceWriteRequest
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class FileApiTest {
    @Test fun mentionResultsPreferEntriesAndFallBackToLegacyDirectories() {
        val reply = json("directories" to JSONArray().put("legacy"))
        assertEquals(listOf(WorkspacePathSuggestion("legacy", true)), reply.workspacePathSuggestions())
        reply.put("entries", JSONArray()
            .put(json("path" to "src", "kind" to "directory"))
            .put(json("path" to "src/code.kt", "kind" to "file")))
        assertEquals(
            listOf(WorkspacePathSuggestion("src", true), WorkspacePathSuggestion("src/code.kt", false)),
            reply.workspacePathSuggestions(),
        )
    }

    @Test fun onlyConfirmedWritesSucceedAndConflictsStayDistinguishable() {
        fun result(status: String) = json("result" to json("status" to status, "error" to "write rejected"))
        result("written").ensureWorkspaceWrite()
        assertThrows(WorkspaceWriteConflict::class.java) { result("conflict").ensureWorkspaceWrite() }
        val failure = assertThrows(java.io.IOException::class.java) { result("error").ensureWorkspaceWrite() }
        assertEquals("write rejected", failure.message)
    }

    @Test fun saveKeepsTheEditedVersionEvenWhenFileMetadataChanges() {
        val base = json("modifiedAt" to "before", "revision" to "r1")
        val request = workspaceWriteRequest("/repo", "note.txt", "new", base)
        base.put("modifiedAt", "after").put("revision", "")
        assertEquals("before", request.getString("expectedModifiedAt"))
        assertEquals("r1", request.getString("expectedRevision"))
        assertEquals("new", request.getString("content"))
        val legacy = workspaceWriteRequest("/repo", "note.txt", "next", base)
        assertFalse(legacy.has("expectedRevision"))
        assertEquals("after", legacy.getString("expectedModifiedAt"))
    }

    @Test fun previewAcceptsBothOversizeResponsesAndNeverEnablesEditingPartialText() {
        val file = json("kind" to "text", "content" to "", "modifiedAt" to "v1", "size" to FILE_PREVIEW_LIMIT)
        val reply = json("file" to file)
        val preview = reply.workspaceFileSnapshot()
        assertFalse(preview.tooLarge)
        assertTrue(preview.editable)
        for (change in listOf(
            "kind" to "binary", "content" to Json.NULL, "content" to "x".repeat(400000),
            "modifiedAt" to "", "truncated" to true, "size" to FILE_PREVIEW_LIMIT + 1,
        )) {
            val altered = Json(file.toString()).put(change.first, change.second)
            assertFalse(change.first, json("file" to altered).workspaceFileSnapshot().editable)
        }
        assertTrue(reply.put("tooLarge", true).workspaceFileSnapshot().tooLarge)
        assertTrue(reply.put("tooLarge", false).put("file", file.put("size", FILE_PREVIEW_LIMIT + 1))
            .workspaceFileSnapshot().tooLarge)
    }
}
