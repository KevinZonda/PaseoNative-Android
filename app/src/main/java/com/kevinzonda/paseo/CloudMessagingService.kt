package com.kevinzonda.paseo

import android.app.*
import android.content.Intent
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.core.protocol.ACTIONS
import com.kevinzonda.paseo.core.protocol.expoRequest
import com.kevinzonda.paseo.core.protocol.expoToken
import com.kevinzonda.paseo.core.protocol.pushNotice
import com.kevinzonda.paseo.core.protocol.validPushConfig
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.feature.notifications.*
import com.kevinzonda.paseo.ui.Request
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal object CloudTransport {
    val configured = validPushConfig(
        BuildConfig.PN_FIREBASE_SENDER_ID, BuildConfig.PN_FIREBASE_APP_ID, BuildConfig.PN_FIREBASE_PROJECT_ID,
        BuildConfig.PN_FIREBASE_API_KEY, BuildConfig.PN_EXPO_PROJECT_ID,
    )
    val revision = MutableStateFlow(0L)
    private val exchange = Mutex()
    private var cached: Pair<String, String>? = null
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build()
    }

    @Synchronized
    fun initialize(app: Application) {
        check(configured)
        if (FirebaseApp.getApps(app).none { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
            FirebaseApp.initializeApp(app, FirebaseOptions.Builder()
                .setProjectId(BuildConfig.PN_FIREBASE_PROJECT_ID)
                .setApplicationId(BuildConfig.PN_FIREBASE_APP_ID)
                .setApiKey(BuildConfig.PN_FIREBASE_API_KEY)
                .setGcmSenderId(BuildConfig.PN_FIREBASE_SENDER_ID)
                .build())
        }
    }

    suspend fun token(app: Application, storage: Storage) = exchange.withLock {
        initialize(app)
        val pending = CompletableDeferred<String>()
        FirebaseMessaging.getInstance().token.addOnCompleteListener {
            if (it.isSuccessful) pending.complete(it.result)
            else pending.completeExceptionally(IllegalStateException())
        }
        val fcm = checkNotNull(withTimeoutOrNull(30_000) { pending.await() })
        cached?.takeIf { it.first == fcm }?.let { return@withLock it.second }
        withContext(Dispatchers.IO) {
            val installation = storage.load("push-installation").ifBlank {
                uuid().also { storage.save("push-installation", it) }
            }
            val body = expoRequest(app.packageName, BuildConfig.PN_EXPO_PROJECT_ID, installation, fcm)
            val request = Request.Builder().url("https://exp.host/--/api/v2/push/getExpoPushToken")
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).execute().use {
                check(it.isSuccessful)
                expoToken(Json(it.peekBody(8192).string())).also { token -> cached = fcm to token }
            }
        }
    }
}

class CloudMessagingService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("native", MODE_PRIVATE)
        if (CloudTransport.configured && prefs.getBoolean("notify", false) &&
            !prefs.getStringSet(PUSH_HOSTS, null).isNullOrEmpty()) {
            runCatching { CloudTransport.initialize(application) }
        }
    }

    override fun onNewToken(token: String) {
        CloudTransport.revision.update { it + 1 }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!CloudTransport.configured) return
        val push = pushNotice(message.from, BuildConfig.PN_FIREBASE_SENDER_ID, message.data) ?: return
        val storage = Storage(application)
        val prefs = storage.prefs
        if (!prefs.getBoolean("notify", false)) return
        val uid = prefs.getStringSet(PUSH_HOSTS, null)?.firstOrNull {
            runCatching { storage.load("push-server/$it") }.getOrNull() == push.server
        } ?: return
        if (!push.event.selected(prefs.getStringSet("push-events/$uid", null))) return
        val channel = push.event.channel
        // Only a local launcher intent. Never navigate, execute or approve based on push data.
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled() || !channelEnabled(manager.getNotificationChannel(channel)?.importance)) return
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Paseo Native").setContentText(ui("有新的任务消息"))
            .setContentIntent(tap).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
            .build()
        val id = if (channel == ACTIONS) PUSH_ACTION_NOTIFICATION else PUSH_NOTIFICATION
        runCatching { manager.notify(uid, id, note) }
    }
}
