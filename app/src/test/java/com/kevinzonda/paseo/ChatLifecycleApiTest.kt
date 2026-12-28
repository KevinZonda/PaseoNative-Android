package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.confirmedResume
import org.junit.Assert.*
import org.junit.Test

class ChatLifecycleApiTest {
    @Test fun resumeMayAssignANewIdButMustConfirmTheWorkspaceAndProvider() {
        val old = json("id" to "old", "workspaceId" to "work", "provider" to "codex")
        val new = json("id" to "new", "workspaceId" to "work", "provider" to "codex")
        val reply = json("agent" to new, "status" to "agent_resumed", "agentId" to "new")
        assertSame(new, reply.confirmedResume(old))
        assertThrows(IllegalStateException::class.java) { reply.put("agentId", "other").confirmedResume(old) }
        reply.put("agentId", "new")
        new.put("workspaceId", "other")
        assertThrows(IllegalStateException::class.java) { reply.confirmedResume(old) }
        new.put("workspaceId", "work").put("provider", "other")
        assertThrows(IllegalStateException::class.java) { reply.confirmedResume(old) }
    }
}
