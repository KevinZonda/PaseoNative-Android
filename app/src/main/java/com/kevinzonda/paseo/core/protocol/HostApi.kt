package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.values
import org.json.JSONArray

internal fun Json.hostAllows(permission: String) =
    !has("permissions") || permission in values("permissions")

// Hosts may re-serialize object keys in schema order. Argument and profile order do matter.
internal fun sameHostValue(a: Any?, b: Any?): Boolean = when {
    a is Json && b is Json -> a.length() == b.length() && a.keys().asSequence().all {
        b.has(it) && sameHostValue(a.opt(it), b.opt(it))
    }
    a is JSONArray && b is JSONArray -> a.length() == b.length() &&
        (0 until a.length()).all { sameHostValue(a.opt(it), b.opt(it)) }
    else -> a == b
}

/** Only send indicated patch keys. Arrays, particularly profiles, are replaced as a unit. */
internal fun matchesHostPatch(before: Json, current: Json, patch: Json): Boolean =
    patch.keys().asSequence().all { k ->
        val nested = patch.optJSONObject(k)
        if (nested != null) matchesHostPatch(before.obj(k), current.obj(k), nested)
        else sameHostValue(before.opt(k), current.opt(k))
    }

internal suspend fun Daemon.readHostSettings(): Json =
    rpc("get_daemon_config_request").getJSONObject("config")

internal suspend fun Daemon.writeHostSettings(patch: Json): Json =
    rpc("set_daemon_config_request", json("config" to patch)).getJSONObject("config")

internal suspend fun Daemon.saveProviderSecrets(secrets: Json) {
    rpc("provider.instance.secrets.set.request", secrets)
}

internal suspend fun Daemon.readAgentConfiguration(): Json {
    val config = readHostSettings()
    return json("config" to config, "entries" to providerSnapshot().getJSONArray("entries"))
}
