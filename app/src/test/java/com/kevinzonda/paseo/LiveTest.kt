package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.CreationProgress
import com.kevinzonda.paseo.core.protocol.InterruptedCreation
import com.kevinzonda.paseo.core.protocol.observeInterruptedCreation
import com.kevinzonda.paseo.core.protocol.recovered
import com.kevinzonda.paseo.core.protocol.recoveryProgress
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.chat.Timeline
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveTest {
    @Test
    fun actualDaemon() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val daemon =
                Daemon(
                    Host.create(
                        "test",
                        parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")),
                    ),
                    { _, _ -> },
                )
            try {
                val info = daemon.connect()
                daemon.subscribeSession()
                assertTrue(info.str("serverId").isNotBlank())
                assertTrue(info.str("hostname").isNotBlank())
                assertEquals(info.str("hostname").trim(), daemon.host.hostname)
                assertEquals("test", daemon.host.name)
                val w =
                    daemon
                        .rpc("fetch_workspaces_request", json("subscribe" to Json()))
                        .rows("entries")
                        .first()
                val a =
                    daemon
                        .rpc(
                            "fetch_agents_request",
                            json("scope" to "active", "subscribe" to Json()),
                        )
                        .rows("entries")
                        .map { it.obj("agent") }
                        // The subagent probe can receive a new row between the two reads.
                        .first { it.title == "优化 Android 玻璃材质" }
                val list =
                    daemon.rpc(
                        "agent.timeline.set_subscription.request",
                        json("agentIds" to org.json.JSONArray(listOf(a.str("id")))),
                    )
                assertTrue(list.has("subscriptionId"))
                val t =
                    daemon.rpc(
                        "fetch_agent_timeline_request",
                        json(
                            "agentId" to a.str("id"),
                            "direction" to "tail",
                            "projection" to "projected",
                            "limit" to 50,
                        ),
                    )
                assertTrue(t.rows("entries").isNotEmpty())
                val cwd = w.getString("workspaceDirectory")
                val file =
                    daemon.rpc(
                        "file_explorer_request",
                        json(
                            "cwd" to cwd,
                            "path" to "README.md",
                            "mode" to "file",
                            "acceptBinary" to false,
                        ),
                    )
                assertTrue(file.obj("file").str("content").isNotEmpty())
                assertTrue(
                    daemon.rpc("checkout_status_request", json("cwd" to cwd)).getBoolean("isGit")
                )
                assertTrue(cwd.contains("paseo-native-test-"))
                // Restore a bounded tail, load the missing older page, then catch up from disk.
                val head =
                    daemon.rpc(
                        "fetch_agent_timeline_request",
                        json("agentId" to a.id, "direction" to "tail", "limit" to 1),
                    )
                val projected = Timeline()
                assertTrue(projected.replace(head))
                projected.cursor?.let { before ->
                    val previous =
                        daemon.rpc(
                            "fetch_agent_timeline_request",
                            json(
                                "agentId" to a.id,
                                "direction" to "before",
                                "cursor" to before,
                                "limit" to 49,
                            ),
                        )
                    assertTrue(projected.prepend(previous))
                }
                val prior = History.decode(Json(projected.history()!!.encode().toString()))
                val after =
                    daemon.rpc(
                        "fetch_agent_timeline_request",
                        json(
                            "agentId" to a.id,
                            "direction" to "after",
                            "cursor" to head.getJSONObject("endCursor"),
                        ),
                    )
                val restored = Timeline()
                assertTrue(restored.catchUp(prior, listOf(after)))
                assertEquals(t.rows("entries").size, restored.snapshot().size)
                val fileName = "test-" + uuid() + ".md"
                daemon.rpc(
                    "fs.entry.create.request",
                    json("cwd" to cwd, "parentPath" to ".", "name" to fileName, "kind" to "file"),
                )
                suspend fun read() =
                    daemon
                        .rpc(
                            "file_explorer_request",
                            json("cwd" to cwd, "path" to fileName, "mode" to "file"),
                        )
                        .getJSONObject("file")
                val original = read()
                suspend fun write(text: String) =
                    daemon.rpc(
                        "fs.file.write.request",
                        json(
                            "cwd" to cwd,
                            "path" to fileName,
                            "content" to text,
                            "expectedRevision" to original.getString("revision"),
                            "expectedModifiedAt" to original.getString("modifiedAt"),
                        ),
                    )
                write("这是一个测试\n")
                assertTrue(runCatching { write("stale") }.isFailure)
                assertEquals("这是一个测试\n", read().getString("content"))
                val uploaded = daemon.upload("probe.txt", "text/plain", "attachment".toByteArray())
                assertEquals("uploaded_file", uploaded.str("type"))
                val config = json("title" to "Android 集成测试", "cwd" to cwd, "provider" to "codex")
                val data =
                    json(
                        "workspaceId" to w.id,
                        "idempotencyKey" to uuid(),
                        "clientMessageId" to uuid(),
                        "initialPrompt" to "Hello",
                        "config" to config,
                        "labels" to Json(),
                    )
                val created = daemon.createWithProgress("agent.create.request", data, 120000)
                val key = data.getString("idempotencyKey")
                val receipt = daemon.rpc("creation.subscribe.request", json(
                    "kind" to "agent", "idempotencyKey" to key, "subscribe" to false,
                ))
                assertEquals(created.id, CreationProgress("agent", key).completed(receipt.obj("snapshot"))?.id)
                assertTrue(created.id.isNotBlank())
                val id = json("agentId" to created.id)
                assertTrue(
                    daemon.rpc("agent.queue.sync.request", json("args" to id)).has("snapshot")
                )
                val sent =
                    daemon.rpc(
                        "send_agent_message_request",
                        json(
                            "text" to "Second message",
                            "agentId" to created.id,
                            "messageId" to "msg_" + uuid().replace("-", ""),
                            "activeTurnBehavior" to "interrupt",
                        ),
                    )
                assertTrue(sent.optBoolean("accepted", true))
                assertTrue(daemon.rpc("schedule/list").has("schedules"))
                assertTrue(
                    daemon
                        .rpc("workspace.script.list.request", json("workspaceId" to w.id))
                        .has("scripts")
                )
                assertTrue(daemon.rpc("plugin.list.request").has("plugins"))
                if (info.canBrowseRoute(null)) {
                    daemon.hostChannels.use(info, null, { type, fields -> daemon.rpc(type, fields) }) { linked ->
                        assertTrue(linked.canQueue)
                        linked.queueText(created, "Local link test", "msg_" + uuid().replace("-", ""))
                    }
                }
                // Reopen the same host and recover the original result without submitting a new prompt.
                val pending = InterruptedCreation(CreationProgress("agent", key), info.str("serverId"),
                    w.id, java.io.IOException()).marker(daemon.host.uid, key)
                daemon.close()
                val next = Daemon(daemon.host, { _, _ -> })
                try {
                    val hello = next.connect()
                    next.subscribeSession()
                    val observation = checkNotNull(pending.recoveryProgress(next.host.uid, hello, key, w.id))
                    val snapshot = checkNotNull(next.observeInterruptedCreation(observation, hello))
                    assertEquals(created.id, observation.recovered(snapshot, pending)?.id)
                    assertTrue(next.creating.value.isEmpty())
                    next.rpc("archive_agent_request", id)
                } finally {
                    next.close()
                }
            } finally {
                daemon.close()
            }
        }
    }
}
