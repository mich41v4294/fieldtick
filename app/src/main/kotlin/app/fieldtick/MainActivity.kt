package app.fieldtick

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.fieldtick.ble.FoundDevice
import app.fieldtick.companion.DetectorCompanion
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target
import app.fieldtick.ui.LiveActions
import app.fieldtick.ui.LiveScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {

    private var scanJob: Job? = null
    private var scanning by mutableStateOf(false)
    private val found = mutableStateListOf<FoundDevice>()
    private val commands get() = app.graph.commands

    /** Needed for any survey. */
    private val required = buildList {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Optional: GPS track and find positions (the survey works without it). */
    private val optional = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    private var afterPermissions: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val requiredOk = required.all { res[it] == true || granted(it) }
        if (requiredOk) {
            if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                Toast.makeText(this, "No location permission: the survey runs without GPS track and find positions", Toast.LENGTH_LONG).show()
            }
            afterPermissions?.invoke()
        } else {
            Toast.makeText(this, "Bluetooth and notification permissions are needed", Toast.LENGTH_LONG).show()
        }
        afterPermissions = null
    }

    /** Result of the CompanionDeviceManager confirmation dialog. */
    private var pendingAssociation: Target.Ble? = null
    private val associationLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { _ ->
        val t = pendingAssociation ?: return@registerForActivityResult
        pendingAssociation = null
        val ok = DetectorCompanion.onDialogResult(this, t.address)
        app.graph.session.log(if (ok) "detector associated (CompanionDeviceManager)" else "no companion association; plain connection")
        pendingPick?.invoke() ?: connect(t)
        pendingPick = null
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun withPermissions(block: () -> Unit) {
        val missing = (required + optional).filterNot(::granted)
        if (required.all(::granted) && missing.isEmpty()) return block()
        if (required.all(::granted) && optionalAsked) return block()
        optionalAsked = true
        afterPermissions = block
        permissionLauncher.launch(missing.toTypedArray())
    }

    private var optionalAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val actions = LiveActions(
            onScan = { withPermissions { startScan() } },
            onPick = { d -> withPermissions { pick(Target.Ble(d.address, d.name)) } },
            onSimulator = { withPermissions { connect(Target.Simulator) } },
            onDisconnect = { commands.releaseDetector() },
            onPingWatch = { lifecycleScope.launch { commands.pingWatch() } },
            onLocator = { commands.locatorBeep() },
            onReadSpectrum = { lifecycleScope.launch { commands.readSpectrum() } },
            onCaptureBackground = { commands.captureBackground() },
            onAcknowledge = { commands.acknowledgeAlarms() },
            onAnnounce = { commands.announceNow() },
            onToggleMute = { commands.toggleMute() },
            onMarkFind = { lifecycleScope.launch { commands.markFind() } },
            onRock = {
                if (app.graph.state.value.rock.running) commands.finishRockMeasurement() else commands.startRockMeasurement()
            },
            onToggleRecording = {
                if (app.graph.state.value.recording.active) commands.stopRecording() else commands.startRecording()
            },
            onEnableAudio = { commands.enableAudio() },
        )
        setContent {
            FieldTickTheme {
                val state by app.graph.state.collectAsStateWithLifecycle()
                LiveScreen(state, scanning, found, actions)
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
        // Resume the remembered detector automatically (not after the user released it, not on rotation).
        val saved = commands.savedTarget()
        if (savedInstanceState == null && app.autoResume && saved != null && required.all(::granted)) {
            commands.start(saved)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** "Enable audio" from the survey notification: the activity is visible now, so audio may start. */
    private fun handleIntent(intent: android.content.Intent?) {
        if (intent?.action == RadiacodeService.ACTION_ENABLE_AUDIO) commands.enableAudio()
    }

    /** Doze/app-standby would otherwise throttle the session with the screen off for hours. */
    @android.annotation.SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(android.net.Uri.parse("package:$packageName")),
            )
        }
    }

    private fun startScan() {
        scanJob?.cancel()
        found.clear()
        scanning = true
        scanJob = lifecycleScope.launch {
            try {
                withTimeoutOrNull(15_000) {
                    commands.scan().collect { d ->
                        val i = found.indexOfFirst { it.address == d.address }
                        if (i >= 0) found[i] = d else found += d
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show()
            } finally {
                scanning = false
            }
        }
    }

    /** Offers a CompanionDeviceManager association (auto-reconnect when in range), then connects either way. */
    private fun pick(t: Target.Ble) {
        scanJob?.cancel()
        // The dialog result and the association callback can both fire: connect exactly once per pick.
        val once = java.util.concurrent.atomic.AtomicBoolean(false)
        val go = { runOnUiThread { if (once.compareAndSet(false, true)) connect(t) } }
        pendingPick = go
        DetectorCompanion.associate(
            this, t.address, t.name,
            onPending = { sender ->
                pendingAssociation = t
                runCatching { associationLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
                    .onFailure { pendingAssociation = null; go() }
            },
            onDone = { ok ->
                if (!ok) app.graph.session.log("no companion association; plain connection")
                // While the dialog is showing, wait for its result (the user may still be reading it).
                if (pendingAssociation == null) go()
            },
        )
    }

    private var pendingPick: (() -> Unit)? = null

    private fun connect(t: Target) {
        scanJob?.cancel()
        requestBatteryExemption()
        commands.start(t)
    }
}
