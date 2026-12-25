package dev.quire.compose

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the LAN sync engine reachable while the app is not on screen.
 *
 * The engine lives in this process, so a cached process should be enough for
 * the sockets — until the OS decides a cached app may not use the network.
 * ColorOS did exactly that in the field: the phone's own 127.0.0.1:5878
 * answered for about four seconds after Home, then every connect timed out
 * while the process was neither frozen nor stopped, and bringing the app to
 * the front made the probe answer immediately. A foreground service is the
 * smallest thing that keeps the process out of the cached bucket; the
 * notification is the price, and it is also the honest signal that 同步 is
 * running.
 *
 * It is not, by itself, enough on this OEM: with the service running and
 * POST_NOTIFICATIONS granted, the same probe still timed out a few seconds
 * after Home. What the service buys is a process that keeps running — the
 * sync pump and the outbound direction — and `sync.rs` therefore dials a
 * paired Wi-Fi address on the aggressive cadence instead of waiting for an
 * inbound push the OS will not deliver. The notification also stops OSense
 * logging the app as a "non perceptible fgs app"; both halves are needed.
 *
 * The service does no work of its own — the engine's threads and the
 * ViewModel's four-second pump already do. It is started while the Activity
 * is in front (launch or return-to-front), so Android's background-FGS-start
 * restriction is never exercised; a data-sync FGS that hits its Android 14
 * daily timeout stops itself and is restarted on the next foreground.
 */
class SyncKeepAlive : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A sticky restart would bring back a service with no session behind
        // it after a kill; the Activity opens a new session and starts this
        // again, which is the only state in which sync means anything.
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 14 gives a `dataSync` foreground service a daily budget. When
     * it runs out the system calls this; stopping ourselves is the required
     * answer, and the next return-to-front starts a fresh budget.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onTimeout(startId: Int) {
        stopSelf(startId)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Quire 局域网同步")
            .setContentText("正在与同一网络里的设备保持同步")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "局域网同步",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Quire 在后台保持局域网同步"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "quire-sync"
        private const val NOTIFICATION_ID = 0x51

        /**
         * Start (or re-attach to) the keep-alive. Only call while in front.
         *
         * Best-effort on purpose: an OEM that refuses a foreground service
         * must not take the whole app down with it. Without the service sync
         * still works while the app is on screen — it only loses the
         * background reachability this class exists to add.
         */
        fun start(context: Context) {
            val intent = Intent(context, SyncKeepAlive::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { error ->
                Log.w("QuireSync", "sync keep-alive not started", error)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SyncKeepAlive::class.java))
        }
    }
}
