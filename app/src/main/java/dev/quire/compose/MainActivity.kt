package dev.quire.compose

import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.quire.compose.bridge.Network
import dev.quire.compose.ui.QuireApp

/**
 * The only Activity.
 *
 * It owns four things: edge-to-edge drawing (Compose paints the whole window,
 * including behind the system bars), the foreground signal the debounced writer
 * needs, one line of housekeeping for the retired sync-notification channel,
 * and nothing else — the session belongs to [QuireViewModel], which outlives a
 * configuration change.
 */
class MainActivity : ComponentActivity() {

    private val vm: QuireViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The sync engine opens its UDP and TCP sockets as the ViewModel starts.
        // Bind first so a VPN default route cannot capture them before the
        // physical Wi-Fi callback arrives.
        Network.bindProcessToLanWifi(this)
        // 0.6.29 created this channel for the LAN-sync foreground service. The
        // service is gone (the notification was permanent and the OEM cut the
        // background network anyway), but a channel outlives the code that made
        // it and would sit in this app's notification settings forever.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)
                ?.deleteNotificationChannel("quire-sync")
        }
        setContent { QuireApp(vm) }
    }

    override fun onStart() {
        super.onStart()
        // In front: the writer's tick starts, so edits reach the database about a
        // second after they stop.
        vm.setForeground(true)
    }

    override fun onStop() {
        super.onStop()
        // Away: write now. Android gives no reliable "about to be killed", so the
        // honest policy is to be already written by the time anyone asks.
        vm.setForeground(false)
    }
}
