package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.composer.safeAttachmentName
import com.kevinzonda.paseo.feature.files.stageDocument
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentExportTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun failedOrCancelledTransferNeverCreatesAUserDocument() {
        assertThrows(IOException::class.java) {
            runBlocking {
                stageDocument(cache.root, {
                    it.write(42)
                    throw IOException("disconnected")
                }) { fail("picker opened after a partial download") }
            }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                stageDocument(cache.root, {
                    it.write(42)
                    cancel()
                }) { fail("picker opened after cancellation") }
            }
        }
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }

    @Test fun stagingRewindsBeforePublishingAndCleansUpAfterProviderFailure() {
        val expected = ByteArray(56000) { it.toByte() }
        assertThrows(IOException::class.java) {
            runBlocking {
                stageDocument(cache.root, { it.write(expected) }) {
                    assertArrayEquals(expected, it.readBytes())
                    throw IOException("provider failed")
                }
            }
        }
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }

    @Test fun longNamesKeepTheirExtensionAndFitTheUtf8Budget() {
        assertEquals("x".repeat(236) + ".APK", ("x".repeat(300) + ".APK").safeAttachmentName())
        val chinese = ("目录/" + "图".repeat(86) + ".png").safeAttachmentName()
        assertEquals("图".repeat(78) + ".png", chinese)
        val emojis = ("📷".repeat(100) + ".jpeg").safeAttachmentName()
        assertEquals("📷".repeat(58) + ".jpeg", emojis)
        assertTrue(emojis.toByteArray().size <= 240)
    }
}
