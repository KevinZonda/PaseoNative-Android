package com.kevinzonda.paseo

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.media.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RichImageDecoderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owner = Conversation("host", "work", "chat")

    private fun picture(color: Int): RichImageFile {
        val bitmap = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val data = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, data)
        bitmap.recycle()
        return RichData(data.toByteArray(), "image/png", "screenshot.png").image
    }

    @Test fun returningToAnIdenticalThumbnailHitsMemoryButRefreshingAndClearingDoNot() = runBlocking {
        val decoder = RichImageDecoder(context)
        val file = picture(Color.BLUE)
        suspend fun load(image: RichImageFile, scope: Conversation? = owner, epoch: Long = 0L): DataSource {
            val request = RichImageInput(image, decoder, scope, epoch).request(context, false, false)
                .newBuilder().size(64, 48).build()
            return (decoder.loader.execute(request) as SuccessResult).dataSource
        }
        try {
            assertNull(decoder.loader.diskCache)
            val cache = checkNotNull(decoder.loader.memoryCache)
            assertTrue(cache.maxSize <= 8L * 1024 * 1024)
            assertNotEquals(DataSource.MEMORY_CACHE, load(file))
            assertEquals(DataSource.MEMORY_CACHE, load(file.copy(bytes = file.bytes.copyOf())))
            assertNotEquals(DataSource.MEMORY_CACHE, load(file, null))
            assertNotEquals(DataSource.MEMORY_CACHE, load(file, owner.copy(host = "another")))
            assertNotEquals(DataSource.MEMORY_CACHE, load(file, owner.copy(workspace = "another")))
            assertNotEquals(DataSource.MEMORY_CACHE, load(file, owner.copy(agent = "another")))
            assertNotEquals(DataSource.MEMORY_CACHE, load(file, epoch = 1))
            assertNotEquals(DataSource.MEMORY_CACHE, load(picture(Color.GREEN)))
            decoder.clear()
            assertEquals(0L, cache.size)
            assertNotEquals(DataSource.MEMORY_CACHE, load(file))
        } finally {
            decoder.loader.shutdown()
        }
    }

    @Test fun fullResolutionAndAnimatedImagesBypassThumbnailCache() {
        val decoder = RichImageDecoder(context)
        val file = picture(Color.RED)
        val input = RichImageInput(file, decoder, owner, 1)
        val full = input.request(context, true, false)
        assertEquals(CachePolicy.DISABLED, full.memoryCachePolicy)
        assertEquals(CachePolicy.DISABLED, full.diskCachePolicy)
        assertNotEquals(input.request(context, false, true).memoryCacheKey,
            input.request(context, false, false).memoryCacheKey)
        for (mime in listOf("image/gif", "image/webp", "image/svg+xml", "image/avif")) {
            val source = RichImageInput(file.copy(mime = mime), decoder, owner, 1)
            assertEquals(CachePolicy.DISABLED, source.request(context, false, false).memoryCachePolicy)
        }
    }
}
