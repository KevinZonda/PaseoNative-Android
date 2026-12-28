package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.composer.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PickerEditTest {
    @Test fun diskSnapshotKeepsSourceSeparateFromExportAndRestoresSharedStrokes() = runBlocking {
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, uuid())
        val source = PhotoSource("before.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
        val mark = PhotoMark(PhotoTool.Text, listOf(Offset(5f, 7f)), 0, 16f, "测试", 1)
        val first = PhotoFrame(Rect(0f, 0f, 320f, 240f), marks = listOf(mark))
        val edit = PhotoEdit(source, listOf(first, first.copy(turns = 2)))
        val photo = PendingFile.Photo("after.png", "image/png", byteArrayOf(8, 9).b64(), edit)
        try {
            PickerEdit.save(folder, photo) { saved ->
                val orphan = File(folder, "old-edit").apply { writeText("orphan") }
                PickerEdit.removeOrphans(folder)
                assertFalse(orphan.exists())
                assertEquals(photo.data, saved.image.readBytes().b64())
                val attachment = saved.attachment()
                assertEquals(photo.data, attachment.data)
                val restored = checkNotNull(attachment.edit)
                assertEquals(edit.frames, restored.frames)
                assertArrayEquals(source.bytes, restored.source.bytes)
                assertSame(restored.frames.first().marks.single(), restored.frames.last().marks.single())
                saved.delete()
                assertTrue(folder.listFiles().orEmpty().isEmpty())
            }
            val failure = runCatching { PickerEdit.save(folder, photo) { error("closed") } }
            assertTrue(failure.isFailure)
            assertTrue(folder.listFiles().orEmpty().isEmpty())
        } finally {
            folder.delete()
        }
    }
}
