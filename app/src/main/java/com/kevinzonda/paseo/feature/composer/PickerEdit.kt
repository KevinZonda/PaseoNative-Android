package com.kevinzonda.paseo.feature.composer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.ui
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// An edit can outlive its selection. Keep only handles in the picker, even for large originals.
// The flattened preview is separate so that scrolling never has to load an undo stack.
internal class PickerEdit private constructor(
    folder: File,
    private val name: String,
    private val mime: String,
    val encodedLength: Int,
) {
    val image = File(folder, session + uuid())
    private val history = File(folder, session + uuid())

    fun delete() {
        image.delete()
        history.delete()
    }

    // Private, same-process scratch files only. No deserialization of provider-owned data.
    fun restore(): PhotoEdit = DataInputStream(history.inputStream().buffered()).use { input ->
        with(input) {
            val source = PhotoSource(readUTF(), readUTF(), ByteArray(readInt()).also { readFully(it) })
            val marks = List(readInt()) {
                val tool = PhotoTool.entries[readInt()]
                val points = List(readInt()) { Offset(readFloat(), readFloat()) }
                PhotoMark(tool, points, readInt(), readFloat(), readUTF(), readInt())
            }
            val frames = List(readInt()) {
                val crop = Rect(readFloat(), readFloat(), readFloat(), readFloat())
                PhotoFrame(crop, readInt(), List(readInt()) { marks[readInt()] })
            }
            PhotoEdit(source, frames)
        }
    }

    fun attachment(): PendingFile.Photo {
        val data = image.readBytes().b64()
        check(data.length == encodedLength)
        return PendingFile.Photo(name, mime, data, restore())
    }

    private fun write(edit: PhotoEdit) = DataOutputStream(history.outputStream().buffered()).use { output ->
        with(output) {
            writeUTF(edit.source.name)
            writeUTF(edit.source.mime)
            writeInt(edit.source.bytes.size)
            write(edit.source.bytes)
            // Adjacent undo steps typically share every stroke except the last.
            val ids = IdentityHashMap<PhotoMark, Int>()
            val marks = mutableListOf<PhotoMark>()
            for (frame in edit.frames) for (mark in frame.marks) {
                if (ids.putIfAbsent(mark, marks.size) == null) marks.add(mark)
            }
            writeInt(marks.size)
            for (mark in marks) {
                writeInt(mark.tool.ordinal)
                writeInt(mark.points.size)
                mark.points.forEach { writeFloat(it.x); writeFloat(it.y) }
                writeInt(mark.color)
                writeFloat(mark.width)
                writeUTF(mark.text)
                writeInt(mark.turns)
            }
            writeInt(edit.frames.size)
            for (frame in edit.frames) {
                val crop = frame.crop
                writeFloat(crop.left)
                writeFloat(crop.top)
                writeFloat(crop.right)
                writeFloat(crop.bottom)
                writeInt(frame.turns)
                writeInt(frame.marks.size)
                frame.marks.forEach { writeInt(ids.getValue(it)) }
            }
        }
    }

    companion object {
        // retain survives configuration changes but not process death. Only another process's
        // scratch files can be orphans, regardless of how long a live picker has been open.
        private val session = uuid()

        fun removeOrphans(folder: File) {
            folder.listFiles()?.forEach { if (it.isFile && !it.name.startsWith(session)) it.delete() }
        }

        suspend fun save(folder: File, photo: PendingFile.Photo, commit: (PickerEdit) -> Unit) {
            val entry = PickerEdit(folder, photo.name, photo.mime, photo.data.length)
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    entry.image.writeBytes(photo.data.bytes64())
                    entry.write(checkNotNull(photo.edit))
                }
                commit(entry)
            } catch (error: Exception) {
                entry.delete()
                if (error is IOException) throw IllegalArgumentException(ui("无法保存图片"), error)
                throw error
            }
        }
    }
}
