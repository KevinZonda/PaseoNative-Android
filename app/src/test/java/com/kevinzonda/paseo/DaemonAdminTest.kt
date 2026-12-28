package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.keepsHostPassword
import com.kevinzonda.paseo.core.protocol.daemonMetrics
import com.kevinzonda.paseo.core.protocol.passwordFields
import com.kevinzonda.paseo.core.protocol.validDaemonPassword
import com.kevinzonda.paseo.feature.host.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DaemonAdminTest {
    private val direct = Endpoint("wss://machine.example/ws", id = "server")
    private val tail = direct.copy(url = "wss://machine.tail.ts.net/ws", tailscale = true)
    private val host = Host("uid", "Desk", direct, "private", "public", listOf(tail))

    @Test fun separatePermissionsAndFeatureGates() {
        val features = json("daemonStatusRpc" to true, "daemonDiagnostics" to true, "tailscale" to true,
            "daemonConfigReload" to true, "daemonPasswordManagement" to true)
        val info = json("features" to features)
        val state = json("state" to "waiting")
        assertTrue(state.tailEnabled())
        assertTrue(DaemonAdmin(info).canToggle(state))
        assertFalse(DaemonAdmin(info).canToggle(json("state" to "unavailable")))
        assertFalse(DaemonAdmin(info).canToggle(json("state" to "on", "lockedBy" to "launch")))
        info.put("permissions", JSONArray(listOf("daemon.read")))
        assertTrue(DaemonAdmin(info).diagnostics)
        assertFalse(DaemonAdmin(info).canToggle(state))
        assertFalse(DaemonAdmin(info).reload)
        info.put("permissions", JSONArray(listOf("daemon.manage")))
        assertTrue(DaemonAdmin(info).reload)
        assertFalse(DaemonAdmin(info).diagnostics)
        assertFalse(DaemonAdmin(info).password)
        info.put("permissions", JSONArray(listOf("daemon.manage", "access.manage")))
        assertTrue(DaemonAdmin(info).password)
        info.put("features", Json())
        assertFalse(DaemonAdmin(info).password)
        assertFalse(DaemonAdmin(info).reload)
        assertFalse(DaemonAdmin(Json()).visible)
    }

    @Test fun passwordRemovalSendsExplicitNullAndWhitespaceIsPreserved() {
        val remove = passwordFields("current", null)
        assertTrue(remove.has("password"))
        assertTrue(remove.isNull("password"))
        assertEquals("current", remove.getString("currentPassword"))
        val first = passwordFields(null, " new pass ")
        assertFalse(first.has("currentPassword"))
        assertEquals(" new pass ", first.getString("password"))
        assertFalse(validDaemonPassword("1234567"))
        assertTrue(validDaemonPassword("界".repeat(24)))
        assertFalse(validDaemonPassword("界".repeat(25)))
    }

    @Test fun settingFirstPasswordThenRotatingAndRemovingUpdatesReconnectRoutes() {
        assertTrue(host.keepsHostPassword())
        val first = checkNotNull(host.afterPasswordChange(host, null, "new pass"))
        assertTrue(first.routes.all { it.password == "new pass" })
        val rotated = checkNotNull(first.afterPasswordChange(first, "new pass", "next pass"))
        assertTrue(rotated.routes.all { it.password == "next pass" })
        assertTrue(rotated.keepsHostPassword())
        assertEquals(host, rotated.afterPasswordChange(rotated, "next pass", null))
    }

    @Test fun changedIdentityAndIndependentCredentialsCannotReceiveThePassword() {
        assertNull(host.copy(uid = "other").afterPasswordChange(host, null, "new pass"))
        assertNull(host.copy(publicKey = "other").afterPasswordChange(host, null, "new pass"))
        assertNull(host.copy(daemonKey = "other").afterPasswordChange(host, null, "new pass"))
        assertNull(host.copy(endpoint = direct.copy(id = "other")).afterPasswordChange(host, null, "new pass"))
        val mixed = host.copy(alternatives = listOf(
            tail.copy(password = "independent"),
            tail.copy(id = "other"),
            tail.copy(key = "wrong-key"),
        ))
        assertFalse(mixed.keepsHostPassword())
        val changed = checkNotNull(mixed.afterPasswordChange(mixed, null, "new pass"))
        assertEquals("new pass", changed.endpoint.password)
        assertEquals(mixed.alternatives, changed.alternatives)
        val edited = host.copy(alternatives = listOf(tail.copy(url = "wss://new-address/ws")))
        assertEquals(edited.alternatives, edited.afterPasswordChange(host, null, "new pass")?.alternatives)
    }

    @Test fun diagnosticsOmitLogTailPathsAndUnknownFields() {
        val report = "Daemon process\n  PATH: /secret\n  RSS: 32 MB\nSystem\n  token: secret\n" +
            "  CPU cores: 8\nTools\n  Error: secret\nSystem\n  CPU cores: injected"
        assertEquals(mapOf("Daemon process" to listOf("RSS  32 MB"), "System" to listOf("CPU cores  8")),
            daemonMetrics(report))
    }

    @Test fun reloadDistinguishesAppliedRestartAndOverride() {
        val result = reloadSummary(json("appliedPaths" to JSONArray(listOf("active")),
            "restartRequiredPaths" to JSONArray(listOf("later")),
            "overrideControlledPaths" to JSONArray(listOf("override"))))
        assertEquals(listOf("active", "later", "override"), result.lines().map { it.substringAfter("  ") })
    }
}
