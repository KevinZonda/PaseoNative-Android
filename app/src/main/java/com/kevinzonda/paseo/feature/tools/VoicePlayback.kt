package com.kevinzonda.paseo.feature.tools

import android.media.MediaDataSource
import android.media.MediaPlayer
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.ui
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*

// Local Sherpa sends pcm;rate=NNNN, OpenAI can send bare pcm (24 kHz) or
// complete encoded clips. Give Android's decoder a WAV header for raw PCM16.
internal fun voiceClip(format: String, bytes: ByteArray): ByteArray {
    val fields = format.lowercase().removePrefix("audio/").split(';').map { it.trim() }
    if (fields.first() != "pcm") return bytes
    val rate = fields.firstOrNull { it.startsWith("rate=") }?.substringAfter('=')?.toIntOrNull() ?: 24000
    require(rate in 8000..192000 && bytes.size % 2 == 0 && fields.none { it.startsWith("bits=") && it != "bits=16" })
    return ByteBuffer.allocate(44 + bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt(36 + bytes.size)
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(rate)
        putInt(rate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray())
        putInt(bytes.size)
        put(bytes)
    }.array()
}

private class VoiceData(private val data: ByteArray) : MediaDataSource() {
    override fun getSize() = data.size.toLong()
    override fun close() = Unit
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= data.size) return -1
        val start = position.toInt()
        val count = minOf(data.size - start, size)
        data.copyInto(buffer, offset, start, start + count)
        return count
    }
}

internal suspend fun playVoice(part: Json) {
    val data = withContext(Dispatchers.Default) {
        val audio = part.str("audio")
        check(audio.length in 1..16_777_216) { ui("无法播放语音回复") }
        VoiceData(voiceClip(part.str("format"), audio.bytes64()))
    }
    val player = MediaPlayer()
    val finished = CompletableDeferred<Unit>()
    try {
        player.setAudioAttributes(voiceAudioAttributes())
        player.setDataSource(data)
        player.setOnPreparedListener {
            try {
                it.start()
            } catch (e: IllegalStateException) {
                finished.completeExceptionally(IOException(ui("无法播放语音回复"), e))
            }
        }
        player.setOnCompletionListener { finished.complete(Unit) }
        player.setOnErrorListener { _, _, _ ->
            finished.completeExceptionally(IOException(ui("无法播放语音回复")))
            true
        }
        player.prepareAsync()
        withTimeoutOrNull(300_000) { finished.await() } ?: throw IOException(ui("无法播放语音回复"))
    } finally {
        player.release()
    }
}
