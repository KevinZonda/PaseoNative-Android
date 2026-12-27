package com.kevinzonda.paseo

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
        val c = Daemon(Host.create("relay", endpoint), { _, _ -> })
        runBlocking {
            try {
                assertEquals("fixture", c.connect().str("serverId"))
                val value = "多字节 ✓ ".repeat(25000)
                assertEquals(value, c.rpc("echo", json("data" to value)).str("data"))
            } finally {
                c.close()
            }
        }
    }
}
