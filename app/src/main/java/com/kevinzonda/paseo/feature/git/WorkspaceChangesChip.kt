package com.kevinzonda.paseo.feature.git

import android.icu.number.Notation
import android.icu.number.NumberFormatter
import android.icu.number.Precision
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.navigation.TaskDockButton
import com.kevinzonda.paseo.ui
import java.math.RoundingMode
import java.util.Locale

internal data class WorkspaceChangeSummary(val additions: Long, val deletions: Long)

private fun Json.count(key: String): Long? =
    (opt(key) as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }

// The composer tracks the workspace's diff stat even when the working tree is clean.
internal fun workspaceLineSummary(space: Json?): WorkspaceChangeSummary? {
    val stat = space?.optJSONObject("diffStat") ?: return null
    val added = stat.count("additions") ?: return null
    val deleted = stat.count("deletions") ?: return null
    if (added == 0L && deleted == 0L) return null
    return WorkspaceChangeSummary(added, deleted)
}

// Use the same compact English notation as the upstream diff pill in both UI languages.
private val compactCount by lazy {
    NumberFormatter.withLocale(Locale.US)
        .notation(Notation.compactShort())
        .precision(Precision.maxFraction(1))
        .roundingMode(RoundingMode.HALF_UP)
}

private fun diffCount(value: Long): String =
    if (value < 1000) value.toString() else compactCount.format(value).toString().lowercase(Locale.US)

@Composable
internal fun WorkspaceChangesChip(summary: WorkspaceChangeSummary, backdrop: CouiBackdrop, open: () -> Unit) {
    val positive = if (LocalDark.current) green else Color(0xff107352)
    val negative = palette.error
    val caption = remember(summary, positive, negative) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = positive)) { append("+${diffCount(summary.additions)}") }
            append("  ")
            withStyle(SpanStyle(color = negative)) { append("-${diffCount(summary.deletions)}") }
        }
    }
    val description = ui("查看工作区改动") + ui("，") +
        "+${displayCount(summary.additions)} -${displayCount(summary.deletions)}"
    TaskDockButton(
        backdrop, LocalGlassLevel.current, open,
        Modifier.semantics {
            contentDescription = description
        },
    ) {
        BasicText(
            caption,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}
