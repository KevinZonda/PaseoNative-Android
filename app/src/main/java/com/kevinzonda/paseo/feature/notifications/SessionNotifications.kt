package com.kevinzonda.paseo.feature.notifications

import android.app.*
import android.content.*
import android.os.SystemClock
import androidx.core.net.toUri
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.R
import com.kevinzonda.paseo.core.network.objects
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.ACTIONS
import com.kevinzonda.paseo.core.protocol.MESSAGES
import com.kevinzonda.paseo.core.storage.Storage
import org.json.JSONArray



private const val OPEN = "com.kevinzonda.paseo.OPEN_ALERT"
private const val TICKETS = "alert-tickets"
private const val CHILD = 101
private const val SUMMARY = 102

internal enum class NotificationAccess { Available, AppBlocked, ChannelsBlocked }

internal fun channelEnabled(importance: Int?) =
    importance != null && importance != NotificationManager.IMPORTANCE_NONE

internal fun notificationAccess(appEnabled: Boolean, messages: Int?, actions: Int?) = when {
    !appEnabled -> NotificationAccess.AppBlocked
    channelEnabled(messages) || channelEnabled(actions) -> NotificationAccess.Available
    else -> NotificationAccess.ChannelsBlocked
}

// The exported launcher receives an opaque, single-use ticket. Device names, request IDs
// and chat text are never parsed from an external intent. A tap cannot approve a request.
internal class SessionNotifications(private val app: Application, private val storage: Storage) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val recent = AttentionDebounce()
    private val posted = mutableMapOf<String, Long>()
    private val tickets = linkedMapOf<String, AlertRoute>()

    private var channelLocale: java.util.Locale? = null

    init {
        runCatching {
            JSONArray(storage.load(TICKETS).ifBlank { "[]" }).objects().forEach { j ->
                tickets[j.str("token")] = AlertRoute.read(j)
            }
        }
        refreshChannelNames()
    }

    fun refreshChannelNames() {
        if (channelLocale == uiLocale) return
        channelLocale = uiLocale
        manager.createNotificationChannels(listOf(
            NotificationChannel(MESSAGES, ui("任务完成"), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(ACTIONS, ui("需要处理"), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(SYNC_CHANNEL, ui("任务进度"), NotificationManager.IMPORTANCE_LOW),
        ))
    }

    fun allowed(channel: String) = manager.areNotificationsEnabled() &&
        channelEnabled(manager.getNotificationChannel(channel)?.importance)

    fun access() = notificationAccess(
        manager.areNotificationsEnabled(),
        manager.getNotificationChannel(MESSAGES)?.importance,
        manager.getNotificationChannel(ACTIONS)?.importance,
    )

    private fun persist() = runCatching {
        storage.save(TICKETS, if (tickets.isEmpty()) "" else
            JSONArray(tickets.map { (token, route) -> route.encode().put("token", token) }).toString())
    }.isSuccess

    private fun summary(group: String, count: Int) {
        // Canceling a group summary also cancels its remaining children on Android.
        if (count == 0) {
            manager.cancel(group, SUMMARY)
            return
        }
        if (count == 1 && manager.activeNotifications.none {
                it.id == SUMMARY && it.tag == group
            }) return
        val channel = if (allowed(MESSAGES)) MESSAGES else ACTIONS
        val notification = Notification.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Paseo Native")
            .setContentText(ui("{0} 个任务有更新", count))
            .setGroup(group).setGroupSummary(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(group, SUMMARY, notification)
    }

    private fun syncTickets() {
        val active = manager.activeNotifications.filter { it.id == CHILD }.map { it.tag }.toSet()
        // The system posts notifications asynchronously. Two rapid events must not
        // invalidate each other's tap intents before NotificationManager lists both.
        val now = SystemClock.elapsedRealtime()
        posted.entries.removeAll { now - it.value >= 2000 }
        tickets.entries.removeAll { it.value.tag !in active && it.value.tag !in posted }
    }

    fun show(a: Attention) {
        val channel = if (a.urgent) ACTIONS else MESSAGES
        if (!allowed(channel) || !recent.accept(a, SystemClock.elapsedRealtime())) return
        syncTickets()
        val route = a.route
        val ticket = uuid()
        tickets.entries.removeAll { it.value.tag == route.tag }
        if (tickets.size >= 32) cancel { it == tickets.values.first() }
        tickets[ticket] = route
        if (!persist()) {
            tickets.remove(ticket)
            return
        }
        val intent = Intent(app, MainActivity::class.java)
            .setAction(OPEN).setData("paseo-alert://open/$ticket".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(app, 0, intent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(if (a.urgent) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Paseo Native").setContentText(ui("有新的任务消息")).build())
            .setContentTitle(a.title).setContentText(a.body).setSubText(a.location)
            .setStyle(Notification.BigTextStyle().bigText(a.body))
            .setGroup(route.group).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true).setContentIntent(tap)
        val label = when {
            a.review && route.request.isNotBlank() -> ui("核对请求")
            route.terminal -> ui("打开终端")
            else -> ui("打开会话")
        }
        builder.addAction(Notification.Action.Builder(null, label, tap)
            .setAuthenticationRequired(true).build())
        manager.notify(route.tag, CHILD, builder.build())
        posted[route.tag] = SystemClock.elapsedRealtime()
        summary(route.group, tickets.values.count { it.group == route.group })
    }

    fun consume(intent: Intent): AlertRoute? {
        if (intent.action != OPEN) return null
        val token = intent.data?.lastPathSegment ?: return null
        val route = tickets.remove(token) ?: return null
        persist()
        manager.cancel(route.tag, CHILD)
        syncTickets()
        summary(route.group, tickets.values.count { it.group == route.group })
        return route
    }

    fun cancel(predicate: (AlertRoute) -> Boolean) {
        val removed = tickets.filterValues(predicate)
        if (removed.isEmpty()) return
        removed.forEach { (token, route) ->
            manager.cancel(route.tag, CHILD)
            tickets.remove(token)
        }
        syncTickets()
        persist()
        removed.values.map { it.group }.distinct().forEach { g ->
            summary(g, tickets.values.count { it.group == g })
        }
    }
}
