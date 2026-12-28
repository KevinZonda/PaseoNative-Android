package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.WorkspacePathSuggestion
import com.kevinzonda.paseo.core.protocol.workspaceFileSnapshot
import com.kevinzonda.paseo.core.protocol.workspacePathSuggestions
import com.kevinzonda.paseo.feature.files.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.feature.media.tooLarge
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
