package com.kevinzonda.paseo.feature.git

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.ui

internal data class WorkspaceChangeSummary(val files: Int?, val additions: Long, val deletions: Long)

private fun Json.count(key: String): Long? =
    (opt(key) as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }

// The workspace list's shortstat compares with the merge base, whereas Changes shows
// uncommitted files. Only reuse the cheaper totals when HEAD is not ahead of either ref.
internal fun workspaceLineSummary(space: Json?): WorkspaceChangeSummary? {
    val git = space?.optJSONObject("gitRuntime") ?: return null
    if (git.opt("isDirty") != true || git.obj("aheadBehind").count("ahead") != 0L ||
        git.count("aheadOfOrigin") != 0L
    ) return null
    val stat = space.optJSONObject("diffStat") ?: return null
    val added = stat.count("additions") ?: return null
    val deleted = stat.count("deletions") ?: return null
    if (added == 0L && deleted == 0L) return null
    return WorkspaceChangeSummary(null, added, deleted)
}

internal fun changeSummary(files: List<Json>?): WorkspaceChangeSummary? {
    if (files.isNullOrEmpty()) return null
    var added = 0L
    var deleted = 0L
    for (file in files) {
        if (file.str("path").isBlank() || file.str("status") == "too_large") return null
        added += file.count("additions") ?: return null
        deleted += file.count("deletions") ?: return null
        if (added < 0 || deleted < 0) return null
    }
    return WorkspaceChangeSummary(files.size, added, deleted)
}

@Composable
internal fun WorkspaceChangesChip(summary: WorkspaceChangeSummary?, open: () -> Unit) {
    val fallback = ui("工作区改动")
    val label = when (val files = summary?.files) {
        null -> fallback
        1 -> ui("1 个文件有改动")
        else -> ui("{0} 个文件有改动", displayCount(files))
    }
    val positive = if (LocalDark.current) green else Color(0xff107352)
    val negative = palette.error
    val caption = buildAnnotatedString {
        append(label)
        if (summary != null) {
            if (summary.additions > 0) withStyle(SpanStyle(color = positive)) {
                append("  +${displayCount(summary.additions)}")
            }
            if (summary.deletions > 0) withStyle(SpanStyle(color = negative)) {
                append("  −${displayCount(summary.deletions)}")
            }
        }
    }
    val action = ui("查看工作区改动")
    Row(
        Modifier.semantics {
            role = Role.Button
            contentDescription = if (summary == null) action else action + ui("，") + caption.text
        }.tactile(open)
            .padding(vertical = 7.dp)
            .background(ink.copy(alpha = if (LocalDark.current) .08f else .045f), CircleShape)
            .border(.5.dp, ink.copy(alpha = .09f), CircleShape)
            .heightIn(min = 34.dp)
            .padding(start = 11.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(I.Difference, null, Modifier.size(16.dp), muted)
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val style = TextStyle(color = ink.copy(alpha = .83f), fontSize = 13.sp,
                fontWeight = FontWeight.Medium, lineHeight = 18.sp, fontFeatureSettings = "tnum")
            // Never truncate a number into a misleading partial count on narrow screens.
            val width = rememberTextMeasurer().measure(caption, style, maxLines = 1).size.width
            BasicText(
                if (width > constraints.maxWidth) AnnotatedString(fallback) else caption,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(I.ChevronRight, null, Modifier.size(14.dp), muted)
    }
}
