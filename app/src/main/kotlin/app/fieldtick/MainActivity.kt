package app.fieldtick

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import app.fieldtick.engine.AudioProblem
import app.fieldtick.importer.IntentUriExtractor
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target
import app.fieldtick.ui.shell.AppRequest
import app.fieldtick.ui.shell.FieldTickAppRoot
import app.fieldtick.ui.shell.ShellViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The single activity. Hosts [FieldTickAppRoot]; translates intents (notification taps, "Enable audio")
 * into [AppRequest]s; resumes the remembered detector on a cold start.
 */
class MainActivity : ComponentActivity() {

    private val shell: ShellViewModel by viewModels { ShellViewModel.factory(app) }
    private val requests = Channel<AppRequest>(Channel.BUFFERED)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            FieldTickAppRoot(
                shell = shell,
                requests = requests.receiveAsFlow(),
                onMapFocus = { app.graph.mapFocus.value = it },
            )
        }
        if (savedInstanceState == null) handleIntent(intent)
        // Once per process — also after process death, when the activity comes back with saved state.
        if (!app.resumeAttempted) {
            app.resumeAttempted = true
            resumeRememberedDetector()
        }
    }

    override fun onResume() {
        super.onResume()
        // A survey started in the background (CDM presence, restart) waits for a visible moment to start audio:
        // opening the app is that moment.
        val s = app.graph.state.value
        // So is a dead audio output (the engine restarts it then).
        if (s.isRunning && (s.audio.backgroundAudioBlocked || s.health.audio == AudioProblem.OUTPUT_DEAD)) {
            app.graph.commands.enableAudio()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // "Enable audio" from the survey notification: the activity is visible now, so audio may start.
        if (intent.action == RadiacodeService.ACTION_ENABLE_AUDIO) app.graph.commands.enableAudio()
        if (intent.action == RadiacodeService.ACTION_ENABLE_AUDIO || intent.getStringExtra(EXTRA_OPEN) == OPEN_LIVE) {
            requests.trySend(AppRequest.OpenLive)
            return
        }
        val incoming = IntentUriExtractor.extract(intent)
        if (incoming.isNotEmpty()) {
            // Persisted in AppGraph so cold-start shares survive until onboarding finishes.
            app.graph.pendingImportUris.value = incoming
            requests.trySend(AppRequest.OpenImport)
        }
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            app.graph.usbMonitor.onDeviceAttached(device)
            requests.trySend(AppRequest.OpenLive)
        }
    }

    /** Cold start: reconnect to the remembered detector (not after "Release detector"), reading prefs off the main thread. */
    private fun resumeRememberedDetector() {
        lifecycleScope.launch {
            val target = withContext(Dispatchers.IO) { if (app.autoResume) app.savedTarget() else null } ?: return@launch
            // Each target declares the permissions its own transport needs. In particular, audio
            // auto-resume must not be blocked by Bluetooth and LAN must not require it either.
            if (requiredPermissionsForTarget(target).any { !granted(it) }) return@launch
            if (app.graph.state.value.isRunning) return@launch
            runCatching { app.graph.commands.start(target) }
                .onFailure { app.graph.session.log("auto-resume failed: ${it.message}") }
        }
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** Extra on activity intents: which screen to show. */
        const val EXTRA_OPEN = "app.fieldtick.OPEN"
        const val OPEN_LIVE = "live"

        /** Intent that opens the app on the Live tab (notification taps). */
        fun openLiveIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN, OPEN_LIVE)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Runtime permissions required to auto-resume [target]; USB permission is requested by the session. */
        fun requiredPermissionsForTarget(target: Target): List<String> = when (target) {
            is Target.Ble, is Target.Spp -> listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            )
            is Target.Audio -> listOf(Manifest.permission.RECORD_AUDIO)
            is Target.Lan -> listOf(Manifest.permission.INTERNET) + LocalNetworkPermission.requiredRuntimePermissions()
            else -> emptyList()
        }
    }
}
