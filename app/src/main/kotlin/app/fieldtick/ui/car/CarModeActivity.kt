package app.fieldtick.ui.car

import app.fieldtick.ui.share.ShareChooser
import android.content.ClipData
import app.fieldtick.MainActivity
import app.fieldtick.car.RevisitPin
import app.fieldtick.car.CarModeForeground
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.ui.permissions.rememberPermissionGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The car survey screen as its own activity (docs/design/CAR_MODE.md): it keeps the screen on, follows the device
 * between portrait and a landscape dash mount, and dims itself at night (dark theme unless switched off in its options, and a lower window brightness
 * when the system is in dark mode). Closing it never stops the drive: the survey and recording live in the service.
 */
class CarModeActivity : ComponentActivity() {
    private val vm: CarViewModel by viewModels { CarViewModel.factory(app) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val ui by vm.ui.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val night = ui.alwaysDark || systemDark
            val gate = rememberPermissionGate()
            // The car screen can be dark while the system is light ("Always dark"): the status and navigation bar icons
            // must follow the screen, not the system, or they vanish (dark icons on a near-black screen).
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !night
                    isAppearanceLightNavigationBars = !night
                }
            }
            DisposableEffect(systemDark) {
                setBrightness(if (systemDark) NIGHT_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
                onDispose { setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
            }
            val actions = remember(vm) {
                CarScreenActions(
                    onStart = vm::start,
                    onConfirmReplace = vm::confirmReplace,
                    onDismissReplace = vm::dismissReplace,
                    onStop = vm::stop,
                    onMarkSpot = vm::markSpot,
                    onToggleMute = vm::toggleMute,
                    onSetPassenger = vm::setPassenger,
                    onClose = vm::close,
                    onDismissSummary = vm::dismissSummary,
                    onExport = { format, trim -> vm.export(format, trim) },
                    onSetBinDistance = { v -> vm.setOptions { it.copy(binDistanceM = v) } },
                    onSetTooFast = { v -> vm.setOptions { it.copy(tooFastKmh = v) } },
                    onSetVoiceCues = { v -> vm.setOptions { it.copy(voiceCues = v) } },
                    onSetSuggest = { v -> vm.setOptions { it.copy(suggestEnter = v) } },
                    onSetAlwaysDark = vm::setAlwaysDark,
                    onGrantLocation = { gate.ask(JitFeature.LOCATION) { } },
                    onAcknowledgeAlarms = vm::acknowledgeAlarms,
                    onNavigateToSpot = { pin, n -> navigateTo(pin, n) },
                )
            }
            LaunchedEffect(vm) {
                vm.effects.collect { e ->
                    when (e) {
                        is CarEffect.Message -> Toast.makeText(this@CarModeActivity, e.text, Toast.LENGTH_SHORT).show()
                        is CarEffect.Share -> share(e)
                        CarEffect.Close -> finish()
                    }
                }
            }
            FieldTickTheme(display = ui.display, darkTheme = night) {
                CarScreen(ui, actions)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.graph.carSuggestion.carModeOpen = true
        CarModeForeground.active = true
    }

    override fun onStop() {
        app.graph.carSuggestion.carModeOpen = false
        CarModeForeground.active = false
        super.onStop()
    }

    /** Opens the app on the map, guiding to a spot of the drive (never from a moving car's lock: summary only). */
    private fun navigateTo(pin: RevisitPin, number: Int) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_NAVIGATE_SPOT)
                .putExtra(MainActivity.EXTRA_LAT, pin.lat)
                .putExtra(MainActivity.EXTRA_LON, pin.lon)
                .putExtra(MainActivity.EXTRA_WALL_MS, pin.wallMs)
                .putExtra(MainActivity.EXTRA_NAME, getString(R.string.car_spot_n, number))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    private fun setBrightness(value: Float) {
        window.attributes = window.attributes.also { it.screenBrightness = value }
    }

    private suspend fun share(e: CarEffect.Share) {
        val ok = runCatching {
            val uri = withContext(Dispatchers.IO) { app.graph.data.files.uriFor(e.file) }
            val send = Intent(Intent.ACTION_SEND)
                .setType(e.mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(e.file.name, uri)
            startActivity(ShareChooser.create(this, send))
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w("CarMode", "share failed", it)
        }.isSuccess
        if (!ok) Toast.makeText(this, R.string.car_export_failed, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val NIGHT_BRIGHTNESS = 0.3f

        fun intent(context: Context): Intent = Intent(context, CarModeActivity::class.java)
    }
}
