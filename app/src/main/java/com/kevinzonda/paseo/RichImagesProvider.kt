package com.kevinzonda.paseo

import android.content.*
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.kevinzonda.paseo.feature.media.RichImageFile
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

// The chooser gets a read grant for one unpredictable URI. No plaintext staging files, even
// if the user cancels the chooser or Android kills the host process.
class RichImagesProvider : ContentProvider() {
    private companion object {
        val items = LinkedHashMap<Uri, RichImageFile>()

        fun lookup(uri: Uri): RichImageFile? = synchronized(items) { items[uri] }
    }

    internal object Share {
        private fun publish(context: Context, image: RichImageFile): Uri {
            val app = context.applicationContext
            val uri =
                Uri.Builder()
                    .scheme(ContentResolver.SCHEME_CONTENT)
                    .authority(app.packageName + ".share-images")
                    .appendPath(UUID.randomUUID().toString())
                    .appendPath(image.name)
                    .build()
            val oldest =
                synchronized(items) {
                    items[uri] = image
                    if (items.size > 2) items.keys.first() else null
                }
            if (oldest != null) expire(app, oldest)
            Handler(Looper.getMainLooper()).postDelayed({ expire(app, uri) }, 5 * 60_000L)
            return uri
        }

        fun copy(context: Context, image: RichImageFile) {
            val uri = publish(context, image)
            try {
                val clip = ClipData.newUri(context.contentResolver, ui("图片"), uri)
                checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            } catch (e: RuntimeException) {
                expire(context, uri)
                throw e
            }
        }

        fun launch(context: Context, image: RichImageFile) {
            val uri = publish(context, image)
            val send =
                Intent(Intent.ACTION_SEND).apply {
                    type = image.mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(ui("图片"), uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            try {
                context.startActivity(Intent.createChooser(send, ui("分享图片")))
            } catch (e: RuntimeException) {
                expire(context, uri)
                throw e
            }
        }

        private fun expire(app: Context, uri: Uri) {
            if (synchronized(items) { items.remove(uri) } != null)
                app.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = lookup(uri)?.mime

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val image = lookup(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        val row = cursor.newRow()
        columns.forEach { column ->
            row.add(
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> image.name
                    OpenableColumns.SIZE -> image.bytes.size.toLong()
                    else -> null
                }
            )
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val image = lookup(uri) ?: throw FileNotFoundException()
        return openPipeHelper(uri, image.mime, null, image) { pipe, _, _, _, data ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe).use {
                    it.write(requireNotNull(data).bytes)
                }
            } catch (_: IOException) {
                // Recipient stopped reading.
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()
}
