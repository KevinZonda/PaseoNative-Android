package com.kevinzonda.paseo.feature.notifications

import android.app.Application
import android.app.NotificationManager
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.kevinzonda.paseo.CloudTransport
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.Hint
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Line
import com.kevinzonda.paseo.design.Toggle
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal const val PUSH_HOSTS = "push-hosts"
internal const val PUSH_NOTIFICATION = 104
internal const val PUSH_ACTION_NOTIFICATION = 106

internal class CloudPush(private val model: PaseoModel) {
    private val app = model.getApplication<Application>()
    private val storage = model.storage
    private val prefs = storage.prefs
    private var hosts by mutableStateOf(prefs.getStringSet(PUSH_HOSTS, null).orEmpty().toSet())
    private val states = mutableStateMapOf<String, Set<PushEvent>>()
    val failures = mutableStateMapOf<String, Boolean>()
    fun enabled(uid: String) = uid in hosts

    fun events(uid: String): Set<PushEvent> = states[uid] ?: run {
        val saved = prefs.getStringSet("push-events/$uid", null)
        PushEvent.entries.filterTo(mutableSetOf()) { it.selected(saved) }
    }

    fun change(uid: String, selected: Set<PushEvent>) {
        states[uid] = selected
        prefs.edit { putStringSet("push-events/$uid", selected.map { it.key }.toSet()) }
    }

    fun enable(uid: String, value: Boolean) {
        if (value) {
            if (model.active?.uid != uid || !model.notify || !CloudTransport.configured ||
                model.daemon?.host?.endpoint?.protectsPushToken() != true || !model.info.supportsPrivatePush()) return
            if (runCatching { storage.save("push-server/$uid", model.info.str("serverId")) }.isFailure) {
                model.error = ui("无法保存推送设置")
                return
            }
        } else {
            val manager = app.getSystemService(NotificationManager::class.java)
            manager.cancel(uid, PUSH_NOTIFICATION)
            manager.cancel(uid, PUSH_ACTION_NOTIFICATION)
        }
        hosts = if (value) hosts + uid else hosts - uid
        prefs.edit { putStringSet(PUSH_HOSTS, hosts) }
        failures.remove(uid)
    }

    fun disableAll() = hosts.forEach { enable(it, false) }

    suspend fun remove(uid: String) {
        enable(uid, false)
        val owner = model.connections.find { it.host.uid == uid }
        val socket = owner?.daemon
        val binding = runCatching { Json(storage.load("push-token/$uid")) }.getOrNull()
        storage.save("push-token/$uid", "")
        storage.save("push-server/$uid", "")
        prefs.edit { remove("push-events/$uid") }
        states.remove(uid)

        // The socket writer is asynchronous. Wait briefly for revocation before disconnecting.
        val token = binding?.str("token").orEmpty()
        if (socket == null || !socket.host.endpoint.protectsPushToken() || token.isBlank() ||
            binding?.str("server") != owner.info.str("serverId")) return
        try {
            socket.unregisterHostPush(token, disconnecting = true)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // Offline registrations expire on the host.
        }
    }

    suspend fun subscribe(owner: HostSession, socket: Daemon, allowed: () -> Boolean) {
        val uid = owner.host.uid
        val server = owner.info.str("serverId")
        if (!socket.host.endpoint.protectsPushToken() ||
            owner.info.obj("features").opt("pushTokenRevocation") != true) return
        fun desired() = allowed() && enabled(uid) && CloudTransport.configured && owner.info.supportsPrivatePush()
        snapshotFlow { if (desired()) events(uid) else null }
            .combine(CloudTransport.revision) { events, _ -> events }
            .collectLatest { selected ->
                while (currentCoroutineContext().isActive && owner.daemon === socket) {
                    try {
                        val key = "push-token/$uid"
                        val old = storage.load(key).takeIf { it.isNotBlank() }?.let { Json(it) }
                        if (old != null && old.str("server") != server) return@collectLatest
                        val token = if (selected != null && storage.load("push-server/$uid") == server)
                            CloudTransport.token(app, storage) else null
                        if (old != null && old.str("token") != token) {
                            socket.unregisterHostPush(old.getString("token"))
                            storage.save(key, "")
                        }
                        if (selected == null || token == null || owner.daemon !== socket || !desired()) {
                            failures.remove(uid)
                            return@collectLatest
                        }
                        storage.save(key, json("server" to server, "token" to token).toString())
                        socket.registerHostPush(token, selected)
                        failures.remove(uid)
                        delay(24 * 60 * 60 * 1000L) // The daemon expires registrations after 48 hours.
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        failures[uid] = true
                        delay(60_000)
                    }
                }
            }
    }
}

@Composable
internal fun CloudPushSettings(m: PaseoModel) {
    val cloud = m.notices.cloud
    val uid = m.active?.uid
    if (uid == null || !CloudTransport.configured) {
        Hint(ui("仅在连接期间接收提醒。主机会优先提醒最近 3 分钟内活跃的设备，长时间离开或应用退出后可能收不到。"), Modifier.padding(16.dp))
        return
    }
    val enabled = cloud.enabled(uid)
    val supported = m.daemon?.host?.endpoint?.protectsPushToken() == true && m.info.supportsPrivatePush()
    if (supported || enabled) {
        val title = ui("此主机的离线推送")
        Line(I.NotificationsNone, title, m.active?.name.orEmpty(),
            end = { Toggle(title, enabled) { cloud.enable(uid, it) } })
        Hint(ui("通过 Expo 和 Google FCM 推送任务提醒。会传输设备令牌和任务标识，隐藏消息预览。断开连接后，主机注册最多保留 48 小时。"), Modifier.padding(16.dp))
    }
    if (!supported) Hint(ui("离线推送需要加密连接，且主机须支持隐藏预览和撤销推送。"), Modifier.padding(16.dp))
    if (cloud.failures[uid] == true) Hint(ui("推送设置同步失败，将自动重试。"), Modifier.padding(16.dp))
    if (!enabled) return
    val selected = cloud.events(uid)
    for (event in PushEvent.entries) {
        val label = when (event) {
            PushEvent.Permission -> ui("会话需要审批")
            PushEvent.Error -> ui("会话出错")
            PushEvent.Finished -> ui("会话任务完成")
            PushEvent.TerminalInput -> ui("终端需要输入")
            PushEvent.TerminalFinished -> ui("终端任务完成")
        }
        Line(I.NotificationsNone, label, end = {
            Toggle(label, event in selected) {
                cloud.change(uid, if (it) selected + event else selected - event)
            }
        })
    }
}
