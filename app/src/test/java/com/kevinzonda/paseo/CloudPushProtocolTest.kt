package com.kevinzonda.paseo

import org.junit.Assert.*
import org.junit.Test

class CloudPushProtocolTest {
    @Test fun noCloudTransportWithoutConsistentClientConfig() {
        val project = "12345678-1234-1234-1234-123456789abc"
        val key = "A".repeat(39)
        assertTrue(validPushConfig("123", "1:123:android:abcd", "project", key, project))
        assertFalse(validPushConfig("", "", "", "", ""))
        assertFalse(validPushConfig("123", "1:456:android:abcd", "project", key, project))
        assertFalse(validPushConfig("123", "1:123:android:abcd", "project", key, ""))
    }

    @Test fun requiresEncryptedTransportAndAllPrivacyFeatures() {
        assertFalse(Endpoint("ws://localhost").protectsPushToken())
        assertTrue(Endpoint("wss://host").protectsPushToken())
        assertTrue(Endpoint("ws://relay", key = "daemon").protectsPushToken())
        val features = json("pushTokenRevocation" to true, "pushNotificationPreferences" to true)
        val hello = json("serverId" to "host", "features" to features)
        assertFalse(hello.supportsPrivatePush())
        features.put("pushNotificationHidePreviews", "true")
        assertFalse(hello.supportsPrivatePush())
        features.put("pushNotificationHidePreviews", true)
        assertTrue(hello.supportsPrivatePush())
    }

    @Test fun sendsExplicitPreferencesWithoutPreviewsOrPlugins() {
        val prefs = pushRegistration("expo", setOf(PushEvent.Error)).getJSONObject("preferences")
        assertTrue(prefs.getBoolean("hidePreviews"))
        assertFalse(prefs.obj("plugins").getBoolean("enabled"))
        assertTrue(prefs.obj("events").getBoolean("agentError"))
        assertFalse(prefs.obj("events").getBoolean("terminalNeedsInput"))
        assertEquals(5, prefs.obj("events").length())
    }

    @Test fun onlyAcceptExpoTokensFromTheExchange() {
        val request = expoRequest("pkg", "project", "TEST", "fcm-token")
        assertEquals("fcm", request.str("type"))
        assertEquals("test", request.str("deviceId"))
        fun parse(value: String) = expoToken(json("data" to json("expoPushToken" to value)))
        assertEquals("ExponentPushToken[abc_12-]", parse("ExponentPushToken[abc_12-]"))
        assertEquals("ExpoPushToken[abc]", parse("ExpoPushToken[abc]"))
        assertTrue(runCatching { parse("fcm-token") }.isFailure)
    }

    @Test fun onlyRecognizesBoundedAgentAndTerminalPayloadsFromTheSender() {
        val payload = json("serverId" to "s", "agentId" to "a")
        fun parse(sender: String = "123") = pushServer(sender, "123", mapOf("body" to payload.toString()))
        assertEquals("s", parse())
        assertNull(parse("other"))
        payload.remove("agentId")
        assertNull(parse())
        payload.put("terminalId", "t")
        assertEquals("s", parse())
        payload.put("kind", "plugin")
        assertNull(parse())
        assertNull(pushServer("123", "123", mapOf("body" to "{")))
    }
}
