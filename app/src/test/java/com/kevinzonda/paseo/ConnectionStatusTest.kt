package com.kevinzonda.paseo

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStatusTest {
    private fun owner() = HostSession(Host("id", "Host", Endpoint("ws://localhost:1"), "", "")).apply {
        disconnectedAt = 500
    }

    @Test fun transientLossIsQuietButDetailsReflectItImmediately() {
        val session = owner().apply { wasOnline = true }
        assertEquals(ConnectionPhase.Connected, session.phaseAt(2499))
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(501, grace = false))
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(2500))
        session.status = "正在重连"
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(10499))
        assertEquals(ConnectionPhase.Offline, session.phaseAt(10500))
    }

    @Test fun aNewHostNeverAppearsConnectedAndRefusalBypassesGrace() {
        val session = owner()
        assertEquals(ConnectionPhase.Connecting, session.phaseAt(501))
        assertEquals(ConnectionPhase.Offline, session.phaseAt(10500))
        session.wasOnline = true
        session.status = "连接被拒绝"
        assertEquals(ConnectionPhase.Refused, session.phaseAt(501))
    }
}
