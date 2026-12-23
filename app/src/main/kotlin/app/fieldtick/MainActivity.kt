package app.fieldtick

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.fieldtick.ble.FoundDevice
import app.fieldtick.ble.RadiacodeScanner
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.ui.LiveActions
import app.fieldtick.ui.LiveScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {

    private var scanJob: Job? = null
    private var scanning by mutableStateOf(false)
    private val found = mutableStateListOf<FoundDevice>()

    private val permissions = buildList {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private var afterPermissions: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.isNotEmpty() && res.values.all { it }) afterPermissions?.invoke()
        else Toast.makeText(this, "Bluetooth and notification permissions are needed", Toast.LENGTH_LONG).show()
        afterPermissions = null
    }

    private fun withPermissions(block: () -> Unit) {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) block()
        else { afterPermissions = block; permissionLauncher.launch(permissions) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val session = app.session
        val actions = LiveActions(
            onScan = { withPermissions { startScan() } },
            onPick = { d -> connect(Target.Ble(d.address, d.name)) },
            onSimulator = { withPermissions { connect(Target.Simulator) } },
            onDisconnect = { app.autoResume = false; RadiacodeService.stop(this) },
            onPingWatch = { lifecycleScope.launch { app.wear.ping() } },
            onLocator = { session.withClient("locator beep") { it.playLocatorSignal() } },
            onReadSpectrum = {
                session.withClient("spectrum", bulk = true) { c ->
                    val s = c.readSpectrum()
                    session.log("spectrum: ${s.durationS}s, ${s.totalCounts} counts, a=${s.a0}/${s.a1}/${s.a2}")
                }
            },
        )
        setContent {
            FieldTickTheme {
                val state by session.state.collectAsStateWithLifecycle()
                val watch by app.wear.status.collectAsStateWithLifecycle()
                val log by session.log.collectAsStateWithLifecycle()
                LiveScreen(state, log, watch, scanning, found, actions)
            }
        }
        // Resume the remembered detector automatically (not after the user released it, not on rotation).
        if (savedInstanceState == null && app.autoResume && app.savedTarget() != null &&
            permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        ) {
            RadiacodeService.start(this)
        }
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
                    RadiacodeScanner(this@MainActivity).scan().collect { d ->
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

    private fun connect(t: Target) {
        scanJob?.cancel()
        requestBatteryExemption()
        app.saveTarget(t)
        app.autoResume = true
        app.session.start(t)
        RadiacodeService.start(this)
    }
}
