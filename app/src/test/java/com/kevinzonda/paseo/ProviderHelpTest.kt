package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.host.canEditAuthentication
import com.kevinzonda.paseo.feature.provider.hasProviderIssue
import com.kevinzonda.paseo.feature.provider.providerLoginLink
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProviderHelpTest {
    private fun host(vararg permissions: String) = json(
        "permissions" to JSONArray(permissions.toList()),
        "features" to json("pluginAuthentication" to true),
    )

    private val read = host("daemon.read")
    private val source = json("id" to "team", "credentialType" to "oauth")
    private val entry = json("provider" to "team", "label" to "team", "extends" to "team")
    private fun linked(type: String? = null) = entry.put(
        "authentication", json("sourceId" to "team", "credentialType" to type),
    )

    @Test fun loginRequiresExplicitLinkAndReadPermission() {
        assertNull(entry.providerLoginLink(read))
        assertNull(linked().providerLoginLink(host("workspace.write")))
        assertNull(linked().providerLoginLink(host("daemon.manage")))
        assertNull(linked().providerLoginLink(Json()))
        assertNotNull(linked().providerLoginLink(read))
        assertFalse(read.canEditAuthentication())
    }

    @Test fun matchOnlyTheLinkedSourceAndCredentialType() {
        val other = json("id" to "other", "label" to "team", "credentialType" to "oauth")
        val link = linked("oauth").providerLoginLink(read)!!
        assertSame(source, link.resolve(listOf(other, source)))
        assertNull(link.resolve(listOf(other)))
        assertNull(link.resolve(listOf(json("id" to "team"))))
        assertNull(link.resolve(listOf(json("id" to "team", "credentialType" to "api-key"))))
        assertSame(source, linked().providerLoginLink(read)!!.resolve(listOf(source)))
    }

    @Test fun malformedLinksDoNotExpandToAllCredentialTypes() {
        assertNull(linked(" ").providerLoginLink(read))
        assertNull(entry.put("authentication", json("sourceId" to "team", "credentialType" to 5))
            .providerLoginLink(read))
        assertNull(entry.put("authentication", json("sourceId" to "")).providerLoginLink(read))
        assertNull(linked().providerLoginLink(read)!!.resolve(listOf(source, source)))
    }

    @Test fun problemRowsStayOutOfHealthyAndDisabledProviders() {
        assertFalse(entry.put("status", "ready").hasProviderIssue())
        assertFalse(entry.put("status", "loading").hasProviderIssue())
        assertTrue(entry.put("status", "unavailable").hasProviderIssue())
        assertTrue(entry.put("status", "error").hasProviderIssue())
        assertFalse(entry.put("enabled", false).hasProviderIssue())
        assertTrue(entry.put("enabled", true).put("status", "ready").put("error", "bad").hasProviderIssue())
    }

    @Test fun missingSecretHasAnActionEvenIfSnapshotOtherwiseLooksReady() {
        val settings = json("fields" to JSONArray().put(json(
            "key" to "token", "required" to true, "type" to "secret",
        )))
        entry.put("status", "ready").put("instanceSettings", settings)
        assertTrue(entry.hasProviderIssue())
        settings.put("secretStatus", json("token" to true))
        assertFalse(entry.hasProviderIssue())
    }
}
