package com.kevinzonda.paseo.feature.host

import android.content.SharedPreferences
import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.core.protocol.sameHostValue
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.net.URI
import java.time.Instant
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal fun Json.supportsAuthentication() =
    obj("features").optBoolean("pluginAuthentication") && hostAllows("daemon.read")

internal fun Json.canEditAuthentication() = supportsAuthentication() && hostAllows("daemon.manage")

internal fun Json.loginAvailable(): Boolean {
    val status = obj("status")
    return status.str("status") in setOf("connected", "sign_in_required", "error") &&
        status.str("via") != "env_override"
}

internal fun Json.authStart(methodId: String): Json {
    require(loginAvailable() && id.isNotBlank() && methodId.isNotBlank() && rows("methods").any { it.id == methodId })
    return json("sourceId" to id, "methodId" to methodId, "isLocalClient" to false)
}

internal fun Json.activeLogin() = str("state") in setOf("starting", "waiting", "finishing")

internal fun Json.liveChallenge(now: Instant = Instant.now()): Boolean {
    if (str("state") != "waiting") return false
    val step = obj("step")
    return runCatching {
        Instant.parse(str("deadline")) > now &&
            (!step.has("expiresAt") || Instant.parse(step.str("expiresAt")) > now)
    }.getOrDefault(false)
}

internal fun Json.matchesLogin(sourceId: String, attemptId: String) =
    id.isNotBlank() && id == attemptId && str("sourceId") == sourceId

// Accept only a hierarchical HTTP(S) URL with an unambiguous browser destination.
internal fun loginUrl(raw: String): URI? {
    if (raw.length > 4096 || raw.any { it.isISOControl() || it == '\\' }) return null
    return runCatching { URI(raw) }.getOrNull()?.takeIf {
        it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() &&
            it.userInfo == null && it.port <= 65535
    }
}

internal fun loginScope(info: Json, clientId: String, source: Json) =
    JSONArray(listOf(info.str("serverId"), clientId, info.obj("currentAccount").id, info.str("currentCredentialId"),
        source.id, source.str("credentialType"))).toString()

/** Recovery stores only opaque IDs. Neither a challenge nor the user's answer is serialized. */
internal data class LoginReceipt(val attempt: String, val submitted: String = "") {
    fun encode() = json("id" to attempt, "submittedPrompt" to submitted).toString()

    fun canAnswer(snapshot: Json, prompt: String) = snapshot.id == attempt && prompt.isNotBlank() &&
        prompt != submitted && snapshot.obj("prompt").id == prompt && snapshot.liveChallenge()

    companion object {
        fun read(encoded: String?): LoginReceipt? = runCatching {
            val saved = Json(encoded ?: return null)
            LoginReceipt(saved.getString("id"), saved.str("submittedPrompt")).takeIf { it.attempt.isNotBlank() }
        }.getOrNull()
    }
}

internal class AuthenticationHost(private val model: PaseoModel, val client: Daemon, val info: Json) {
    val current get() = model.daemon === client && model.active?.uid == client.host.uid &&
        !client.closed.isCompleted && model.info === info && info.supportsAuthentication()
    var sources by mutableStateOf<List<Json>?>(null)
    var revision by mutableIntStateOf(0)
    var failed by mutableStateOf(false)
    var selected by mutableStateOf<Json?>(null)

    suspend fun observeSources() {
        failed = false
        try {
            client.authEvents.observe("authentication.sources.update", {
                check(current)
                client.rpc("authentication.list_sources.request", json("subscribe" to true), 8000)
            }, client::release) {
                if (current) sources = it.getJSONArray("sources").objects()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            sources = null
            failed = true
        }
    }
}

internal class ServiceLogin(
    val host: AuthenticationHost,
    val original: Json,
    private val prefs: SharedPreferences,
) {
    private val client = host.client
    private val key = loginScope(host.info, client.host.uid, original)
    val source get() = host.sources?.firstOrNull {
        it.id == original.id && it.str("credentialType") == original.str("credentialType")
    }
    val current get() = host.current && host.selected === original && host.info.canEditAuthentication() && source != null
    private var receipt by mutableStateOf(LoginReceipt.read(prefs.getString(key, null)))
    val attemptId get() = receipt?.attempt
    var snapshot by mutableStateOf<Json?>(null)
        private set
    var retry by mutableIntStateOf(0)
    var lost by mutableStateOf(false)
    var notice by mutableStateOf("")
    var pending by mutableStateOf("")
        private set

    private fun rememberReceipt(value: LoginReceipt?) {
        if (value == receipt) return
        receipt = value
        prefs.edit().putString(key, value?.encode()).apply()
    }

    private fun accept(next: Json, expected: String) {
        check(next.matchesLogin(original.id, expected))
        if (!current) return
        snapshot = next
        lost = false
        if (next.str("state") in setOf("succeeded", "cancelled")) {
            rememberReceipt(null)
            host.revision++
        } else if (receipt?.attempt != next.id) rememberReceipt(LoginReceipt(next.id))
    }

    suspend fun observe(id: String) {
        lost = false
        try {
            client.authEvents.observe("authentication.attempt.update", {
                check(current)
                client.rpc("authentication.observe_attempt.request", json("attemptId" to id), 8000)
            }, client::release) {
                if (current && attemptId == id && snapshot?.activeLogin() != false)
                    accept(it.getJSONObject("attempt"), id)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (current && attemptId == id) {
                // A restarted host can forget the ID. Drop stale challenges, retain the
                // submitted prompt marker if the same attempt is later recovered.
                snapshot = null
                lost = true
            }
        }
    }

    private suspend fun run(operation: String, action: suspend () -> Unit) {
        if (!current || pending.isNotEmpty() && !(pending == "input" && operation == "cancel")) return
        pending = operation
        notice = ""
        try {
            action()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Never display arbitrary plugin or transport errors. They can echo credentials.
            if (!current || pending != operation) return
            notice = when {
                operation == "input" -> ui("无法确认提交结果。不会重复发送，请检查登录进度或取消登录。")
                e.message?.startsWith("Authentication was revoked, but the local login") == true ->
                    ui("远程授权已撤销，请断开账号以清除本地登录。")
                else -> ui("操作结果未确认，请刷新并核对登录状态。")
            }
        } finally {
            if (pending == operation) pending = ""
        }
    }

    suspend fun start(methodId: String) = run("start") {
        if (!lost && (snapshot?.activeLogin() == true || snapshot == null && attemptId != null)) return@run
        val fields = checkNotNull(source).authStart(methodId)
        val next = client.rpc("authentication.start.request", fields).getJSONObject("attempt")
        accept(next, next.id)
        retry++
    }

    fun canAnswer(prompt: String) = current && !lost && pending.isEmpty() &&
        snapshot?.let { receipt?.canAnswer(it, prompt) } == true

    suspend fun answer(prompt: String, value: String) {
        if (!canAnswer(prompt) || value.length > 16384) return
        val previous = snapshot ?: return
        run("input") {
            // Reserve before dispatch. A lost acknowledgement must never trigger a replay.
            rememberReceipt(LoginReceipt(previous.id, prompt))
            val fields = json("attemptId" to previous.id, "promptId" to prompt, "value" to value)
            val reply = client.rpc("authentication.input.request", fields)
            if (pending == "input" && snapshot === previous) accept(reply.getJSONObject("attempt"), previous.id)
        }
    }

    suspend fun cancel() = run("cancel") {
        val id = attemptId ?: return@run
        val previous = snapshot
        val reply = client.rpc("authentication.cancel.request", json("attemptId" to id))
        if (!current || attemptId != id) return@run
        if (snapshot === previous) accept(reply.getJSONObject("attempt"), id)
        if (reply.str("outcome") == "too_late") notice = ui("主机正在保存登录，已无法取消。")
    }

    suspend fun disconnect(before: Json, revoke: Boolean) = run("disconnect") {
        val latest = client.rpc("authentication.list_sources.request", timeout = 8000).rows("sources")
            .firstOrNull { it.id == original.id }
        if (!current || latest == null || !sameHostValue(before, latest) || !sameHostValue(before, source) ||
            !latest.loginAvailable() || latest.obj("status").str("status") != "connected" ||
            revoke && !latest.optBoolean("supportsRevoke") || snapshot?.activeLogin() == true
        ) {
            notice = ui("主机设置已变化，请重新核对。")
            host.revision++
            return@run
        }
        client.rpc(if (revoke) "authentication.revoke.request" else "authentication.disconnect.request",
            json("sourceId" to original.id))
        if (current) {
            rememberReceipt(null)
            snapshot = null
            host.revision++
            notice = if (revoke) ui("已撤销并断开账号。") else ui("已断开账号。")
        }
    }
}
