package com.kevinzonda.paseo.feature.notifications

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import java.time.Instant
import java.util.UUID

// Last interaction is not the time a socket opened, retried, or sent a keepalive.
internal class MobilePresence(private val clock: () -> Long = System::currentTimeMillis) {
    private var lastInput = 0L
    private var lastImmediate = 0L
    private var changed = clock()
    private var visible = false
    private var focus: AttentionFocus = AttentionFocus()

    fun visibility(value: Boolean): Boolean {
        if (value == visible) return false
        visible = value
        changed = clock()
        if (value) lastInput = changed
        return true
    }

    fun focus(value: AttentionFocus): Boolean {
        if (value == focus) return false
        focus = value
        return true
    }

    fun input(): Boolean {
        if (!visible) return false
        lastInput = clock()
        if (lastInput >= lastImmediate && lastInput - lastImmediate < 5_000L) return false
        lastImmediate = lastInput
        return true
    }

    fun heartbeat() = json(
        "deviceType" to "mobile",
        "focusedAgentId" to (focus.agent.ifBlank { null } ?: Json.NULL),
        "focusedTerminalId" to (focus.terminal.ifBlank { null } ?: Json.NULL),
        "appVisible" to visible,
        "appVisibilityChangedAt" to Instant.ofEpochMilli(changed).toString(),
        "lastActivityAt" to Instant.ofEpochMilli(lastInput).toString(),
    )
}

internal data class AttentionFocus(val agent: String = "", val terminal: String = "")

internal data class AlertRoute(
    val host: String,
    val space: String,
    val target: String,
    val terminal: Boolean,
    val request: String = "",
) {
    private fun key(vararg items: Any) =
        UUID.nameUUIDFromBytes(org.json.JSONArray(items.toList()).toString().toByteArray()).toString()

    val group get() = "work-" + key(host, space)
    val tag get() = "alert-" + key(host, space, terminal, target)
    fun encode() = json("host" to host, "space" to space, "target" to target,
        "terminal" to terminal, "request" to request)

    fun isFocused(hostId: String?, workspace: String, focus: AttentionFocus) =
        host == hostId && space == workspace && target == (if (terminal) focus.terminal else focus.agent)

    fun matchesAgent(agent: Json) =
        !terminal && agent.id == target && agent.str("workspaceId") == space &&
            agent.str("archivedAt").isEmpty() &&
            (request.isBlank() || agent.rows("pendingPermissions").any { it.id == request })

    fun matchesTerminal(item: Json) =
        terminal && item.id == target && item.str("workspaceId") == space

    companion object {
        fun read(j: Json) = AlertRoute(j.str("host"), j.str("space"), j.str("target"),
            j.getBoolean("terminal"), j.str("request"))
    }
}

internal data class Attention(
    val route: AlertRoute,
    val reason: String,
    val title: String,
    val body: String,
    val timestamp: String,
    val location: String = "",
) {
    val review get() = reason == "permission"
    val urgent get() = review || reason == "needs_input" || reason == "error"

    companion object {
        // Only the daemon knows whether another client is already viewing the conversation.
        fun parse(
            type: String,
            p: Json,
            host: String,
            server: String,
            agents: List<Json>,
            spaces: List<Json>,
        ): Attention? {
            if (p.opt("shouldNotify") != true || host.isBlank()) return null
            val terminal = when (type) {
                "terminal_attention_required" -> true
                "agent_attention_required" -> false
                else -> return null
            }
            val n = if (terminal) p else p.obj("notification")
            val data = if (terminal) p else n.obj("data")
            val reason = p.str("reason")
            val id = p.str(if (terminal) "terminalId" else "agentId")
            if (id.isBlank() || data.str("serverId", server) != server ||
                data.str("reason", reason) != reason || (!terminal && data.str("agentId", id) != id)
            ) return null
            val agent = if (terminal) null else agents.find { it.id == id }
            val ws = data.str("workspaceId").ifBlank {
                if (terminal) {
                    spaces.singleOrNull { it.cwd.isNotBlank() && it.cwd == p.str("cwd") }?.id
                } else agent?.str("workspaceId")
            } ?: return null
            if (ws.isBlank() || agent != null && agent.str("workspaceId") != ws) return null
            val action = if (terminal) when (reason) {
                "needs_input" -> ui("终端等待输入")
                "finished" -> ui("终端任务已完成")
                else -> return null
            } else when (reason) {
                "finished" -> ui("已完成")
                "permission" -> ui("等待确认")
                "error" -> ui("任务出错")
                else -> return null
            }
            val subject = (agent?.title ?: n.str("title")).replace('\n', ' ').take(80)
            return Attention(
                AlertRoute(host, ws, id, terminal), reason,
                if (terminal || subject.isBlank()) action else "$action  $subject",
                n.str("body", action).take(300), p.str("timestamp"),
            )
        }
    }
}

// Timestamps identify agent events. Terminals have no event id, so only collapse a short burst.
internal class AttentionDebounce {
    private data class Recent(val key: Int, val whenMs: Long)
    private val recent = linkedMapOf<String, Recent>()

    fun accept(a: Attention, now: Long): Boolean {
        val tag = a.route.tag
        val key = listOf(a.reason, a.timestamp, a.route.request, a.title, a.body).hashCode()
        val previous = recent[tag]
        val ttl = if (a.timestamp.isBlank()) 2500L else 180_000L
        if (previous != null && previous.key == key && now - previous.whenMs in 0 until ttl)
            return false
        recent.remove(tag)
        recent[tag] = Recent(key, now)
        if (recent.size > 128) recent.remove(recent.keys.first())
        return true
    }
}
