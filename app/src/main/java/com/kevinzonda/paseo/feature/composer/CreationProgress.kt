package com.kevinzonda.paseo.feature.composer

import com.kevinzonda.paseo.core.protocol.CreationProgress
import com.kevinzonda.paseo.ui

internal fun CreationProgress.label(state: String) = when (state) {
    "agent_ready", "prompt_started", "workspace_ready", "completed" -> ui("正在打开会话…")
    else -> if (kind == "workspace") ui("正在创建工作区…") else ui("正在创建会话…")
}
