package dev.quire.compose

import android.Manifest
import android.content.pm.PackageManager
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
 * It owns three things: edge-to-edge drawing (Compose paints the whole window,
 * including behind the system bars), the foreground signal the debounced writer
 * needs, and nothing else — the session belongs to [QuireViewModel], which
 * outlives a configuration change.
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
        // The keep-alive's notification is what makes the foreground service
        // *perceptible*. ColorOS logged the app as a "non perceptible fgs app"
        // and cut its network a few seconds after Home while POST_NOTIFICATIONS
        // was denied; granting it does not by itself restore inbound connects
        // (the engine's Wi-Fi pull cadence is the other half), but it is the
        // state the system is designed to treat as a real foreground service.
        // Asking here costs one system dialog on Android 13+; a denial only
        // hides the row, it does not take the service or sync away.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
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
