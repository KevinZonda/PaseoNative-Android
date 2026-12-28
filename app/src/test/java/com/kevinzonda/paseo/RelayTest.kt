package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class RelayTest {
    @Test
    fun runsAgainstOfficialResponder() {
        Assume.assumeTrue(System.getenv("PN_RELAY") == "1")
        val offer =
            File(
                    System.getenv("TEMP") ?: System.getProperty("java.io.tmpdir"),
                    "pn-relay-offer" + (System.getenv("PN_RELAY_PORT")?.let { "-$it" } ?: ""),
                )
                .readText()
        val endpoint = parseEndpoint(offer)
        require(endpoint.host == "127.0.0.1")
        for (framed in listOf(false, true)) {
            val target = if (framed) endpoint.copy(url = endpoint.url + "&frames=1") else endpoint
            val c = Daemon(Host.create("", target), { _, _ -> })
            runBlocking {
                try {
                    assertEquals("fixture", c.connect().str("serverId"))
                    assertEquals(if (framed) "Studio PC" else "fixture", c.host.name)
                    assertEquals(c.host.name, Host.read(c.host.encode()).name)
                    // Enough entropy to require multiple chunks even after raw DEFLATE.
                    val value = if (framed) kotlin.random.Random(9).nextBytes(1200000).b64()
                        else "多字节 ✓ ".repeat(25000)
                    val echo = c.rpc("echo", json("data" to value))
                    assertTrue(value == echo.str("data"))
                    if (framed) assertTrue(echo.getInt("encoded") > 1)
                    else assertEquals(0, echo.getInt("encoded"))
                } finally {
                    c.close()
                }
            }
        }
    }
}
