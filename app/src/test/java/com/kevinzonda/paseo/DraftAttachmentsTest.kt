package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.PendingFile
import com.kevinzonda.paseo.feature.composer.missingDraftAttachments
import com.kevinzonda.paseo.feature.composer.recordDraftAttachments
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import org.junit.Assert.*
import org.junit.Test

class DraftAttachmentsTest {
    private val photo = PendingFile.Photo("photo.png", "image/png", "secret-photo-data")
    private val doc = PendingFile.Document("note.txt", "text/plain", "content://private", byteArrayOf())
    private val files = listOf(photo, doc)

    @Test fun processRestartWarnsAboutMissingFilesWithoutSavingContentOrUris() {
        val fields = json("prompt" to "Review", "message" to "first").recordDraftAttachments(emptyList(), files)
        val draft = WorkspaceTab(TabKind.Draft, "tab", draft = fields.toString())
        val saved = TabBook().enter("space", draft).encode()
        assertFalse(saved.contains(photo.data))
        assertFalse(saved.contains("private"))
        val restored = TabBook.decode(saved)["space"].current!!.fields()
        assertEquals("Review", restored.str("prompt"))
        assertEquals("first", restored.str("message"))
        assertTrue(restored.missingDraftAttachments(files).isEmpty())
        assertEquals(listOf(photo.name, doc.name), restored.missingDraftAttachments(emptyList()))
    }

    @Test fun replacingOneOfTwoSameNamedFilesDoesNotHideTheOther() {
        val copy = PendingFile.Photo(photo.name, photo.mime, "copy")
        val fields = Json().recordDraftAttachments(emptyList(), listOf(photo, copy))
        fields.recordDraftAttachments(emptyList(), listOf(photo))
        fields.recordDraftAttachments(listOf(photo), files)
        assertEquals(listOf(photo.name), fields.missingDraftAttachments(files))
        fields.recordDraftAttachments(files, files, ignoreMissing = true)
        assertTrue(fields.missingDraftAttachments(files).isEmpty())
        assertEquals(listOf(photo.name, doc.name), fields.missingDraftAttachments(emptyList()))
    }

    @Test fun removedAndEditedFilesDoNotReappearInWarnings() {
        val fields = Json().recordDraftAttachments(emptyList(), files)
        val edited = listOf(PendingFile.Photo("edited.jpg", "image/jpeg", "converted"))
        fields.recordDraftAttachments(files, edited)
        assertEquals(listOf("edited.jpg"), fields.missingDraftAttachments(emptyList()))
        fields.recordDraftAttachments(edited, emptyList())
        assertEquals(0, fields.length())
    }
}
