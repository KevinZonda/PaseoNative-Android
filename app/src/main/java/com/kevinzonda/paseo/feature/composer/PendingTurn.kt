package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.chat.sentKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One send attempt, including upload. A retry can reuse the same message ID. */
internal class PendingTurn(val route: Conversation, val client: Daemon, private val messageId: String) {
    var stopRequested by mutableStateOf(false)

    fun clear(model: PaseoModel) {
        if (model.pendingTurns[route] === this) model.pendingTurns.remove(route)
    }

    fun accept(model: PaseoModel, receipt: SendReceipt) {
        if (model.pendingTurns[route] !== this) return
        if (receipt.queued || receipt.disposition == "out_of_band") return clear(model)

        // The receipt and running status travel independently. Bound the wait so a
        // missing status cannot leave an armed stop for a future turn.
        model.act {
            val ready = withTimeoutOrNull(5_000) {
                snapshotFlow {
                    model.pendingTurns[route] !== this@PendingTurn || model.daemon !== client ||
                        model.activeSession?.findAgent(route.workspace, route.agent)?.busy == true
                }.first { it }
            }
            if (model.pendingTurns[route] !== this) return@act
            clear(model)
            if (ready != true || !stopRequested || model.daemon !== client) return@act
            // cancel_agent_request targets the entire agent. Respect turn IDs when available.
            val agent = model.activeSession?.findAgent(route.workspace, route.agent) ?: return@act
            val active = agent.optJSONObject("activeTurn")?.str("turnId").orEmpty()
            if (active.isNotBlank() && model.openedKey == route) {
                val echoed = model.entries.lastOrNull { it.type == "user_message" && it.sentKey == messageId }
                if (echoed != null && echoed.turn.isNotBlank() && echoed.turn != active) return@act
            }
            model.stopTask(route)
        }
    }
}
