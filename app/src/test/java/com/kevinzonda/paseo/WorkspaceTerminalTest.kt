package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class WorkspaceTerminalTest {
    @Test
    fun workspaceSessionsSurviveDetaching() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val c =
                Daemon(
                    Host.create(
                        "test",
                        parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")),
                    ),
                    { _, _ -> },
                )
            val created = mutableListOf<String>()
            try {
                c.connect()
                c.subscribeSession()
                val spaces = c.rpc("fetch_workspaces_request").rows("entries")
                val first = spaces.first()
                val other = spaces.last()
                assertNotEquals(first.id, other.id)
                suspend fun list(work: Json) =
                    c.rpc(
                            "list_terminals_request",
                            json("workspaceId" to work.id, "cwd" to work.cwd),
                        )
                        .rows("terminals")
                        .map { it.id }
                repeat(2) {
                    val id = uuid()
                    val result =
                        c.rpc(
                                "create_terminal_request",
                                json(
                                    "workspaceId" to first.id,
                                    "cwd" to first.cwd,
                                    "terminalId" to id,
                                ),
                            )
                            .getJSONObject("terminal")
                    created.add(result.id)
                    assertEquals(id, result.id)
                    assertEquals(first.id, result.str("workspaceId"))
                }
                assertEquals(2, created.distinct().size)
                assertTrue(list(first).containsAll(created))
                assertTrue(list(other).none { it in created })
                for (id in created + created.first()) {
                    val sub =
                        c.rpc(
                            "subscribe_terminal_request",
                            json(
                                "terminalId" to id,
                                "restore" to
                                    json("mode" to "visible-snapshot", "scrollbackLines" to 500),
                            ),
                        )
                    assertTrue(sub.has("slot"))
                    c.rpc(
                        "subscription.release.request",
                        json("subscriptionId" to sub.getString("subscriptionId")),
                    )
                }
                assertTrue(list(first).containsAll(created))
            } finally {
                created.forEach { id ->
                    runCatching { c.rpc("kill_terminal_request", json("terminalId" to id)) }
                }
                c.close()
            }
        }
    }
}
