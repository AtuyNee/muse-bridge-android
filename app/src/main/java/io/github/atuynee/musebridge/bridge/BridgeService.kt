package io.github.atuynee.musebridge.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.atuynee.musebridge.R
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.MainActivity

/**
 * Foreground service (type dataSync) that owns the daemon connection while the user works in
 * other apps. Its notification carries a STOP action that triggers the emergency stop.
 */
class BridgeService : Service() {
    private var client: DaemonClient? = null
    private val listener: () -> Unit = { updateNotification() }
    /** Connection state + UI language last shown, so the notification re-renders on either change. */
    private var lastNotifiedState: Pair<BridgeHub.Conn, Lang>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Safety.emergencyStop(this, "notification STOP")
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        io.github.atuynee.musebridge.a11y.A11yDiag.init(this)
        val s = BridgeSettings(this)
        if (!s.isConfigured || !s.bridgeEnabled) {
            BridgeHub.log("bridge not configured or disabled; stopping service")
            stopSelf()
            return START_NOT_STICKY
        }
        if (client == null) {
            val router = CommandRouter(this)
            val c = DaemonClient(
                host = s.host, port = s.port, token = s.token, deviceLabel = s.deviceLabel,
                appVersion = appVersion(),
                capabilities = listOf("layout", "gestures", "screenshot", "affirm", "chat", "graph_patch", "daemon_screenshot", "keyframe_wait", "messages",
                    "ready_options", "timeline"),
                onMessage = { router.handle(it) },
                onConnected = { BridgeHub.send(Safety.statusMsg(this)) }
            )
            client = c
            BridgeHub.client = c
            BridgeHub.addListener(listener)
            c.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        BridgeHub.removeListener(listener)
        client?.stop()
        if (BridgeHub.client === client) BridgeHub.client = null
        client = null
        super.onDestroy()
    }

    /** Android 15+: dataSync services have a daily time budget; stop cleanly when it runs out. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        BridgeHub.log("system foreground-service time limit reached; bridge stopped")
        BridgeSettings(this).bridgeEnabled = false
        stopSelf()
    }

    private fun startInForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification() {
        val shown = BridgeHub.conn to I18n.lang
        if (lastNotifiedState == shown) return
        lastNotifiedState = shown
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val s = BridgeSettings(this)
        s.applyLanguage() // the service may run before any screen loaded the setting
        val paused = if (s.paused) tr("notif.paused") else ""
        // Title/action follow the in-app language (same wording as values/ and values-in/ strings);
        // the channel name lives in system settings and keeps following the system language.
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(tr("notif.title"))
            .setContentText(tr("notif.text", BridgeHub.conn.uiLabel, paused))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, tr("notif.stop"), stop).build())
            .build()
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    companion object {
        const val CHANNEL = "bridge"
        const val NOTIF_ID = 42
        const val ACTION_STOP = "io.github.atuynee.musebridge.STOP"
    }
}
