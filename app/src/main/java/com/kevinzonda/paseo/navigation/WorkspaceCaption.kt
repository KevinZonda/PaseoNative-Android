package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.design.muted

@Composable
internal fun WorkspaceCaption(workspace: String, host: String, compact: Boolean = true) {
    val size = if (compact) 11.sp else 12.sp
    val line = if (compact) 14.sp else 16.sp
    if (workspace.isBlank() || host.isBlank() || workspace == host) {
        Text(workspace.ifBlank { host }, fontSize = size, lineHeight = line, color = muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    // Give a long host at most half the row and let a short one yield space to the workspace.
    BoxWithConstraints {
        val hostLimit = maxWidth * .46f
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(workspace, Modifier.weight(1f, fill = false), fontSize = size, lineHeight = line,
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(" · ", fontSize = size, lineHeight = line, color = muted, maxLines = 1)
            Text(host, Modifier.widthIn(max = hostLimit), fontSize = size, lineHeight = line,
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
