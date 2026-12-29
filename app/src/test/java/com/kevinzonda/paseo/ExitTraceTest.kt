package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.tools.ExitTrace
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ExitTraceTest {
    private fun read(text: String) = ExitTrace.read(23) { text.byteInputStream() }

    @Test fun picksOnlyMainAndRenderFramesAndStripsPrivateFields() {
        val trace = read("""
            ----- pid 23 at 2026-12-12 -----
            Cmd line: private
            "main" prio=5 tid=1 Native
              native: #00 pc 000987aa /private/libhwui.so (android::DrawFrameTask::drawFrame()+24)
              at android.graphics.HardwareRenderer.nSyncAndDrawFrame(Native method)
              at my.app.Example.run(private.kt:90)
              - locked <0x1234> (private)
            "OkHttp private" daemon prio=5 tid=10 Waiting
              at private.request.read(Unknown Source)
            "RenderThread" daemon prio=7 tid=14 Native
              native: #01 pc 01ab /vendor/lib64/egl/libEGL_emulation.so (qemu_pipe_read+18) (BuildId: private)
              native: #02 pc 090b /vendor/lib64/libGLESv2_enc.so ((anonymous namespace)::glBufferDataSyncAEMU_enc+341)
            ----- end 23 -----
            "main" prio=5 tid=1 Waiting
              at private.service.run(Unknown Source)
        """.trimIndent())!!
        assertTrue(trace.contains("main\n  pc 000987aa libhwui.so android::DrawFrameTask::drawFrame"))
        assertTrue(trace.contains("HardwareRenderer.nSyncAndDrawFrame"))
        assertTrue(trace.contains("my.app.Example.run:90"))
        assertTrue(trace.contains("RenderThread\n  pc 01ab libEGL_emulation.so qemu_pipe_read"))
        assertTrue(trace.contains("glBufferDataSyncAEMU_enc"))
        assertFalse(trace.contains("private"))
        assertFalse(trace.contains("0x1234"))
    }

    @Test fun noRawFallbackForMissingOrUnexpectedData() {
        assertNull(ExitTrace.read(23) { null })
        assertNull(ExitTrace.read(23) { throw IOException("expired") })
        assertNull(read("unstructured, private"))
        assertNull(read("----- pid 99 at 12:00 -----\n\"main\" prio=5 tid=1 Native\n at other.app.method(a.kt:1)"))
        assertNull(read("\"main\" prio=5 tid=1 Native\n at https://secret.example/token(abc)"))
    }

    @Test fun capsBytesAndFramesAndClosesTheStream() {
        val dump = "\"main\" prio=5 tid=1 Native\n" + " at app.main.Loop.run(App.kt:1)\n".repeat(20000)
        val input = object : ByteArrayInputStream(dump.toByteArray()) {
            var closed = false
            override fun close() { closed = true }
        }
        val trace = ExitTrace.read(23) { input }!!
        assertEquals(48, trace.lines().count { it.startsWith("  at ") })
        assertTrue(input.available() > 0)
        assertTrue(input.closed)
    }
}
