package com.kevinzonda.paseo

import org.json.JSONArray

internal fun validPushConfig(sender: String, app: String, project: String, apiKey: String, expo: String) =
    sender.matches(Regex("[0-9]+")) && app.matches(Regex("1:$sender:android:[a-fA-F0-9]+")) &&
        project.isNotBlank() && apiKey.matches(Regex("A[\\w-]{38}")) &&
        expo.matches(Regex("[\\da-fA-F]{8}(-[\\da-fA-F]{4}){3}-[\\da-fA-F]{12}"))

internal enum class PushEvent(val key: String, val initial: Boolean) {
    Permission("agentPermission", true),
    Error("agentError", true),
    Finished("agentFinished", false),
    TerminalInput("terminalNeedsInput", true),
    TerminalFinished("terminalFinished", false),
}

internal fun pushRegistration(token: String, events: Set<PushEvent>) = json(
    "token" to token,
    "preferences" to json(
        "enabled" to true,
        "hidePreviews" to true,
        "events" to Json().apply { PushEvent.entries.forEach { put(it.key, it in events) } },
        "plugins" to json("enabled" to false, "muted" to JSONArray()),
    ),
)

internal fun Endpoint.protectsPushToken() = relay || url.startsWith("wss://", ignoreCase = true)

internal fun Json.supportsPrivatePush(): Boolean {
    val features = obj("features")
    return str("serverId").isNotBlank() && listOf(
        "pushTokenRevocation", "pushNotificationPreferences", "pushNotificationHidePreviews",
    ).all { features.opt(it) == true }
}

internal fun expoRequest(packageName: String, project: String, installation: String, fcm: String) = json(
    "type" to "fcm", "deviceId" to installation.lowercase(), "development" to false,
    "appId" to packageName, "deviceToken" to fcm, "projectId" to project,
)

internal fun expoToken(response: Json): String {
    val token = response.obj("data").str("expoPushToken")
    require(token.matches(Regex("""Expo(nent)?PushToken\[[A-Za-z0-9_-]{1,512}]""")))
    return token
}

// Expo's Android data message stores the custom JSON payload under "body".
// Never display user-controlled titles, paths, previews or actions, even on a malformed push.
internal fun pushServer(sender: String?, expected: String, data: Map<String, String>): String? {
    if (expected.isBlank() || sender != expected) return null
    val raw = data["body"]?.takeIf { it.length <= 4096 } ?: return null
    val payload = runCatching { Json(raw) }.getOrNull() ?: return null
    fun id(key: String) = (payload.opt(key) as? String)?.takeIf { it.isNotBlank() && it.length <= 512 }
    if (payload.has("kind") || (id("agentId") == null && id("terminalId") == null)) return null
    return id("serverId")
}
