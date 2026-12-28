package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DeliveryTest {
    @Test fun legacyHostsMustNeverReceiveUnrecognizedSteeringRequests() {
        assertTrue(runCatching { composerRequest(Json(), Json(), "steer", null) }.isFailure)
        val fields = Json()
        val features = json("agentActiveTurnBehaviors" to true)
        assertEquals("send_agent_message_request", composerRequest(fields, features, "steer", null))
        assertEquals("steer", fields.str("activeTurnBehavior"))
    }

    @Test fun acceptanceAloneNeverClaimsSteering() {
        val p = json("agentId" to "a", "accepted" to true)
        assertEquals("", sendReceipt(p, "a", "key").disposition)
        assertEquals("steered", sendReceipt(p.put("disposition", "steered"), "a", "key").disposition)
        assertTrue(sendReceipt(p.put("deliveryStatus", "queued"), "a", "key").queued)
        assertTrue(runCatching { sendReceipt(p.put("messageId", "different"), "a", "key") }.isFailure)
        assertTrue(runCatching { sendReceipt(p.put("messageId", "key"), "b", "key") }.isFailure)
        assertTrue(runCatching { sendReceipt(p.put("accepted", false), "a", "key") }.isFailure)
    }

    @Test fun onlyRetryUnmodifiedSubmissionsWithTheirOriginalId() {
        val delivery = ComposerDelivery()
        fun send(text: String, choice: ComposerAction = ComposerAction.STEER) =
            delivery.begin(choice, text, emptyList(), null).id
        val original = send("test")
        delivery.fail(checkNotNull(delivery.attempt))
        assertEquals(original, send("test"))
        delivery.fail(checkNotNull(delivery.attempt))
        val edited = send("changed")
        assertNotEquals(original, edited)
        delivery.fail(checkNotNull(delivery.attempt))
        val queued = send("changed", ComposerAction.QUEUE)
        assertNotEquals(edited, queued)
        assertNotEquals(queued, send("changed", ComposerAction.QUEUE))
    }

    @Test fun observeQueueAcrossTwoDemoClients() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val endpoint = parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864"))
            val events = Channel<Json>(Channel.UNLIMITED)
            val watcher = Daemon(Host.create("watcher", endpoint), { type, payload ->
                if (type == "agent.queue.update") events.trySend(payload)
            })
            val sender = Daemon(Host.create("sender", endpoint), { _, _ -> })
            try {
                watcher.connect()
                watcher.subscribeSession()
                sender.connect()
                sender.subscribeSession()
                val agent = watcher.rpc("fetch_agents_request", json("scope" to "active", "subscribe" to Json()))
                    .rows("entries").map { it.obj("agent") }.first {
                        it.title == "复查图片上传流程" && it.busy && it.cwd.contains("paseo-native-test-")
                    }
                val queue = LiveQueue(watcher, agent.id)
                queue.install(watcher.rpc("agent.queue.sync.request",
                    json("args" to json("agentId" to agent.id), "subscribe" to Json())))
                val key = "msg_" + uuid().replace("-", "")
                val fields = json("agentId" to agent.id, "messageId" to key,
                    "text" to "queue test", "activeTurnBehavior" to "queue")
                try {
                    val p = sender.rpc("send_agent_message_request", fields)
                    assertTrue(sendReceipt(p, agent.id, key).queued)
                    withTimeout(4000) {
                        while (queue.items.none { it.id == key }) queue.accept(events.receive())
                    }
                    assertEquals("queued", queue.items.first { it.id == key }.str("state"))
                } finally {
                    sender.rpc("agent.queue.withdraw.request", json("agentId" to agent.id, "messageId" to key))
                }
                withTimeout(4000) {
                    while (queue.items.any { it.id == key }) queue.accept(events.receive())
                }
            } finally {
                watcher.close()
                sender.close()
            }
        }
    }
}
