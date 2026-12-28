package com.kevinzonda.paseo.feature.composer

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.values
import org.json.JSONArray

// Persist only display names in the encrypted draft, never URI grants or file content.
// Two attachments can have the same name, so consume one occurrence at a time.
private const val ATTACHMENT_NAMES = "draftAttachmentNames"

internal fun Json.missingDraftAttachments(files: List<PendingFile>): List<String> {
    val missing = values(ATTACHMENT_NAMES).toMutableList()
    files.forEach { missing.remove(it.name) }
    return missing
}

internal fun Json.recordDraftAttachments(
    before: List<PendingFile>,
    after: List<PendingFile>,
    ignoreMissing: Boolean = false,
): Json = apply {
    val missing = if (ignoreMissing) mutableListOf<String>() else missingDraftAttachments(before).toMutableList()
    after.filterNot { it in before }.forEach { missing.remove(it.name) }
    val names = after.map { it.name } + missing
    if (names.isEmpty()) remove(ATTACHMENT_NAMES) else put(ATTACHMENT_NAMES, JSONArray(names))
}
