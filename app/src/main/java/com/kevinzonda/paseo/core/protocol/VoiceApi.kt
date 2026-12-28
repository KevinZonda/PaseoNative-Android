package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json

internal suspend fun Daemon.converse(
    agentId: String,
    capture: suspend ((ByteArray) -> Unit) -> Unit,
    play: suspend (Json) -> Unit,
    update: (VoiceState) -> Unit,
) = voice.converse(
    agentId, closed,
    mode = { fields ->
        rpc("set_voice_mode", fields, timeout = if (fields.optBoolean("enabled")) 30_000 else 5_000)
    },
    send = this::send,
    capture = capture,
    play = play,
    update = update,
)
