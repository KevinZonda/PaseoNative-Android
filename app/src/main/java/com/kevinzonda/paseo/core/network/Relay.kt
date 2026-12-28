package com.kevinzonda.paseo.core.network

import com.southernstorm.noise.protocol.CipherStatePair
import com.southernstorm.noise.protocol.HandshakeState
import com.southernstorm.noise.protocol.Noise
import java.nio.ByteBuffer

/** Protected-only Paseo relay. All Noise primitives and nonce handling belong to noise-java. */
class Relay(key: String) {
    private val handshake =
        HandshakeState("Noise_NK_25519_ChaChaPoly_SHA256", HandshakeState.INITIATOR)
    private var pair: CipherStatePair? = null
    val ready
        get() = pair != null

    val hello: String

    init {
        handshake.remotePublicKey.setPublicKey(key.bytes64(), 0)
        val tag = "paseo-relay-e2ee/1".toByteArray()
        handshake.setPrologue(tag, 0, tag.size)
        handshake.start()
        val data = ByteArray(128)
        val len = handshake.writeMessage(data, 0, byteArrayOf(1, 1), 0, 2)
        val legacy = Noise.createDH("25519")
        legacy.generateKeyPair()
        val pub = ByteArray(32)
        legacy.getPublicKey(pub, 0)
        legacy.destroy()
        hello =
            json(
                    "type" to "e2ee_hello",
                    "key" to pub.b64(),
                    "capabilities" to json("binaryCiphertext" to true),
                    "protected" to json("v" to 1, "message" to data.copyOf(len).b64()),
                )
                .toString()
    }

    var binary = false
        private set

    fun finish(response: Json) {
        check(!ready && response.getString("type") == "e2ee_ready")
        val secure = response.getJSONObject("protected")
        require(secure.getInt("v") == 1)
        val data = secure.getString("message").bytes64()
        val params = ByteArray(2)
        require(
            handshake.readMessage(data, 0, data.size, params, 0) == 2 &&
                params[0].toInt() == 1 &&
                params[1].toInt() in 0..1
        )
        binary = params[1].toInt() == 1
        pair = handshake.split()
        handshake.destroy()
    }

    fun seal(data: ByteArray, isBinary: Boolean): ByteArray {
        require(data.size <= MAX)
        val count = ((data.size + CHUNK - 1) / CHUNK).coerceAtLeast(1)
        val out = ByteBuffer.allocate(data.size + 24 * count)
        repeat(count) { i ->
            val offset = i * CHUNK
            val size = minOf(CHUNK, data.size - offset)
            val plain =
                ByteBuffer.allocate(6 + size)
                    .put(if (isBinary) 1.toByte() else 0.toByte())
                    .put(flags(i, count))
                    .putInt(data.size)
                    .put(data, offset, size)
                    .array()
            out.putShort((size + 22).toShort())
            val written =
                pair!!.sender.encryptWithAd(null, plain, 0, out.array(), out.position(), plain.size)
            out.position(out.position() + written)
        }
        return out.array()
    }

    fun open(record: ByteArray): Pair<Boolean, ByteArray> {
        require(record.isNotEmpty())
        val input = ByteBuffer.wrap(record)
        var result: ByteBuffer? = null
        var kind = -1
        var i = 0
        while (input.hasRemaining()) {
            val size = input.short.toInt() and 65535
            require(size in 22..input.remaining())
            val plain = ByteArray(size - 16)
            pair!!.receiver.decryptWithAd(null, record, input.position(), plain, 0, size)
            input.position(input.position() + size)
            val chunk = ByteBuffer.wrap(plain)
            val type = chunk.get().toInt()
            val marker = chunk.get()
            val total = chunk.int
            require(total in 0..MAX && type in 0..1)
            val count = ((total + CHUNK - 1) / CHUNK).coerceAtLeast(1)
            require(i < count && record.size == total + count * 24 && marker == flags(i, count))
            if (result == null) {
                result = ByteBuffer.allocate(total)
                kind = type
            }
            require(
                type == kind &&
                    total == result.capacity() &&
                    chunk.remaining() == minOf(CHUNK, result.remaining())
            )
            result.put(chunk)
            i++
        }
        require(result != null && !result.hasRemaining())
        return (kind == 1) to result.array()
    }

    private fun flags(index: Int, count: Int) =
        ((if (index == 0) 1 else 0) or (if (index == count - 1) 2 else 0)).toByte()

    private companion object {
        const val CHUNK = 65535 - 22
        const val MAX = 64 * 1024 * 1024
    }
}
