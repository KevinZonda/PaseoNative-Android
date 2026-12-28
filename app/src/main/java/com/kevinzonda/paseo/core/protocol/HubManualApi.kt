package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.uuid
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

// hub.execution.* is served only to the Hub's attached socket. Like "paseo hub run",
// use the Hub's public manual-run API, independently of the paired daemon's credentials.
internal fun hubApiOrigin(input: String): String? {
    val value = input.trim()
    if (!validHubUrl(value) || URI(value).rawPath !in setOf("", "/")) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) return null
    return url.toString().removeSuffix("/")
}

internal fun validHubKey(key: String) = key.isNotEmpty() && key.all { it in '!'..'~' }
private val triggerPattern = Regex("[a-z][a-z0-9_-]*")
internal fun validTriggerName(name: String) = triggerPattern.matches(name)

private fun Json.hubField(name: String) = requireNotNull((opt(name) as? String)?.takeIf { it.isNotBlank() })

internal fun Json.enabledHubTriggers(): List<String> {
    val items = getJSONArray("triggers")
    return (0 until items.length()).mapNotNull { index ->
        val item = items.getJSONObject(index)
        if (item.opt("enabled") != true) null
        else item.hubField("name").takeIf(::validTriggerName)
    }.distinct().sorted()
}

internal class HubInvocation(
    val trigger: String, val project: String, val input: String, val deliveryKey: String = uuid(),
) {
    fun body(): Json {
        require(validTriggerName(trigger) && deliveryKey.isNotBlank())
        return json(
            "projectSlug" to project.trim().ifEmpty { "default" },
            "trigger" to trigger,
            "actor" to "paseo-native",
            "deliveryKey" to deliveryKey,
            "input" to input,
        )
    }

    fun receipt(result: Json): HubReceipt {
        require(result.hubField("deliveryKey") == deliveryKey)
        result.hubField("providerEventReceiptId")
        return HubReceipt(
            result.hubField("configuredTriggerName"),
            result.hubField("triggerRunId"),
            result.hubField("workflowStatus"),
        )
    }
}

internal data class HubReceipt(val name: String, val id: String, val status: String)

internal fun hubApiRequest(origin: String, key: String, run: HubInvocation? = null): HttpRequest {
    require(hubApiOrigin(origin) == origin && validHubKey(key))
    val builder = HttpRequest.Builder().header("Authorization", "Bearer $key")
    if (run == null) return builder.url("$origin/api/v1/triggers").build()
    return builder.url("$origin/api/v1/manual-runs")
        .post(run.body().toString().toRequestBody("application/json".toMediaType()))
        .build()
}

internal class HubHttpFailure(val status: Int) : IOException()

internal val hubHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
}

internal suspend fun <T> requestHub(request: HttpRequest, parse: (Json) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = hubHttpClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (it.code != 200) throw HubHttpFailure(it.code)
                        val source = requireNotNull(it.body).source()
                        require(!source.request(4L * 1024 * 1024 + 1))
                        parse(Json(source.readUtf8()))
                    }
                })
            }
        })
    }
