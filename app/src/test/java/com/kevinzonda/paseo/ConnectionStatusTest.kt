package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.feature.host.ConnectionPhase
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.phaseAt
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

    @Test fun manualRetrySurvivesOfflineThresholdUntilAttemptCompletes() {
        val session = owner().apply { wasOnline = true }
        assertEquals(ConnectionPhase.Offline, session.phaseAt(15000))
        session.manualRetry = true
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(15001))
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(33000, grace = false))
        session.manualRetry = false
        assertEquals(ConnectionPhase.Offline, session.phaseAt(33001))
        assertEquals(500L, session.disconnectedAt)
        session.status = "连接被拒绝"
        session.manualRetry = true
        assertEquals(ConnectionPhase.Reconnecting, session.phaseAt(34000))
        session.stop()
        assertEquals(ConnectionPhase.Refused, session.phaseAt(34001))
    }
}
