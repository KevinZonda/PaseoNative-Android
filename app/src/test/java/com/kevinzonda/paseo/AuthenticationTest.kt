package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.host.*
import com.kevinzonda.paseo.feature.provider.withSetting
import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AuthenticationTest {
    private val info = json(
        "serverId" to "server", "features" to json("pluginAuthentication" to true),
        "currentAccount" to json("id" to "account"), "currentCredentialId" to "credential",
    )
    private val source = json(
        "id" to "provider", "credentialType" to "access",
        "status" to json("status" to "sign_in_required", "reason" to "missing"),
        "methods" to JSONArray().put(json("id" to "browser")),
    )
    private val attempt = json(
        "id" to "attempt", "sourceId" to "provider", "state" to "waiting",
        "deadline" to "2099-12-01T10:00:00Z",
        "step" to json("message" to "private", "actions" to JSONArray().put(json("code" to "SECRET"))),
        "prompt" to json("id" to "prompt", "label" to "answer", "secret" to true),
    )

    @Test fun requiresFeatureAndSeparatesReadingFromManagement() {
        assertFalse(Json().supportsAuthentication())
        assertTrue(info.canEditAuthentication())
        info.put("permissions", JSONArray().put("daemon.read"))
        assertTrue(info.supportsAuthentication())
        assertFalse(info.canEditAuthentication())
        info.put("permissions", JSONArray().put("daemon.manage"))
        assertFalse(info.supportsAuthentication())
        info.put("permissions", JSONArray().put("daemon.read").put("daemon.manage"))
        assertTrue(info.canEditAuthentication())
    }

    @Test fun startIsRemoteAndOnlyOffersRegisteredMethods() {
        val start = source.authStart("browser")
        assertEquals("provider", start.str("sourceId"))
        assertEquals("browser", start.str("methodId"))
        assertFalse(start.getBoolean("isLocalClient"))
        assertTrue(runCatching { source.authStart("unknown") }.isFailure)
        source.put("status", json("status" to "connected", "via" to "env_override"))
        assertFalse(source.loginAvailable())
        assertTrue(runCatching { source.authStart("browser") }.isFailure)
        source.put("status", json("status" to "unavailable"))
        assertFalse(source.loginAvailable())
    }

    @Test fun staleAndExpiredAttemptsNeverAcceptInput() {
        assertTrue(attempt.matchesLogin("provider", "attempt"))
        assertFalse(attempt.matchesLogin("other", "attempt"))
        assertFalse(attempt.matchesLogin("provider", "old"))
        val now = Instant.parse("2031-01-01T00:00:00Z")
        assertTrue(attempt.liveChallenge(now))
        assertFalse(attempt.liveChallenge(Instant.parse(attempt.str("deadline"))))
        attempt.obj("step").put("expiresAt", now.toString())
        assertFalse(attempt.liveChallenge(now))
        attempt.obj("step").remove("expiresAt")
        attempt.put("state", "finishing")
        assertTrue(attempt.activeLogin())
        assertFalse(attempt.liveChallenge(now))
        attempt.put("state", "succeeded")
        assertFalse(attempt.activeLogin())
    }

    @Test fun recoveryOnlyContainsIdsAndPreventsResubmissionAfterLostAck() {
        val fresh = LoginReceipt(attempt.id)
        assertTrue(fresh.canAnswer(attempt, "prompt"))
        assertFalse(fresh.canAnswer(attempt, "old"))
        val encoded = fresh.copy(submitted = "prompt").encode()
        assertEquals(setOf("id", "submittedPrompt"), Json(encoded).keys().asSequence().toSet())
        assertFalse(encoded.contains("SECRET"))
        val restored = checkNotNull(LoginReceipt.read(encoded))
        assertFalse(restored.canAnswer(attempt, "prompt"))
        attempt.obj("prompt").put("id", "next")
        assertTrue(restored.canAnswer(attempt, "next"))
        assertNull(LoginReceipt.read(null))
        assertNull(LoginReceipt.read("bad"))
    }

    @Test fun recoveryNeverCrossesHostClientAccountOrSourceBoundaries() {
        val initial = loginScope(info, "client", source)
        assertNotEquals(initial, loginScope(info, "other", source))
        assertNotEquals(initial, loginScope(info, "client", source.withSetting("id", "other")))
        assertNotEquals(initial, loginScope(info, "client", source.withSetting("credentialType", "other")))
        assertNotEquals(initial, loginScope(info.withSetting("serverId", "other"), "client", source))
        assertNotEquals(initial, loginScope(info.withSetting("currentCredentialId", "other"), "client", source))
        info.obj("currentAccount").put("id", "other")
        assertNotEquals(initial, loginScope(info, "client", source))
    }

    @Test fun restrictsBrowserActionsToUnambiguousWebAddresses() {
        assertEquals("auth.example", loginUrl("https://auth.example/verify?code=token")?.host)
        assertEquals("localhost", loginUrl("http://localhost:1234")?.host)
        listOf("file:///tmp", "javascript:alert()", "intent://foo", "https://example.org@evil.example",
            "https://host\\@example.org/", "http:opaque", "https://host\n/").forEach {
            assertNull(it, loginUrl(it))
        }
    }
}
