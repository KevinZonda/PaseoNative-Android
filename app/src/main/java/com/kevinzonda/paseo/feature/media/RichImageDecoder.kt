package com.kevinzonda.paseo.feature.media

import android.content.Context
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.svg.SvgDecoder
import com.kevinzonda.paseo.core.storage.Conversation
import java.security.MessageDigest
import java.util.Base64

// Private to one model. Never retain a second, weakly referenced pool after LRU eviction.
internal class RichImageDecoder(context: Context) {
    private val instance = lazy {
        ImageLoader.Builder(context.applicationContext)
            .components {
                add(AnimatedImageDecoder.Factory())
                add(SvgDecoder.Factory())
            }
            .diskCache(null)
            .memoryCache(
                MemoryCache.Builder()
                    .maxSizeBytes(minOf(8L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 32))
                    .weakReferencesEnabled(false)
                    .build()
            )
            .build()
    }
    val loader by instance

    fun clear() {
        if (instance.isInitialized()) loader.memoryCache?.clear()
    }
}

// Construct on the image worker. A path or upload ID alone can identify different bytes
// after a refresh. Never retain a data URI, access token or original path in the LRU.
internal class RichImageInput(
    val file: RichImageFile,
    val decoder: RichImageDecoder,
    owner: Conversation?,
    generation: Long,
) {
    private val thumbnail = if (owner != null && owner.host.isNotBlank() &&
        file.mime in listOf("image/jpeg", "image/png", "image/bmp")
    ) {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update("$generation:".toByteArray())
        for (id in listOf(owner.host, owner.workspace, owner.agent)) {
            hash.update((id.length.toString() + ":" + id).toByteArray())
        }
        Base64.getEncoder().encodeToString(hash.digest(file.bytes))
    } else null

    fun request(context: Context, full: Boolean, crop: Boolean): ImageRequest {
        val builder = ImageRequest.Builder(context).data(file.bytes).diskCachePolicy(CachePolicy.DISABLED)
        if (!full && thumbnail != null) {
            // Coil also checks the requested dimensions before accepting a sampled result.
            builder.memoryCacheKey("$thumbnail:$crop")
        } else {
            builder.memoryCachePolicy(CachePolicy.DISABLED)
        }
        if (full && file.width > 0 && file.height > 0 &&
            file.mime in listOf("image/jpeg", "image/png", "image/bmp", "image/heic", "image/heif")
        ) {
            val size = previewDecodeSize(file.width, file.height)
            builder.size(size.width, size.height).precision(Precision.EXACT)
        }
        return builder.build()
    }
}
