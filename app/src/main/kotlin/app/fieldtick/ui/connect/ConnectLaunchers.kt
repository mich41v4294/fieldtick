package app.fieldtick.ui.connect

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.companion.DetectorCompanion
import app.fieldtick.session.Target
import app.fieldtick.ui.permissions.AndroidPermissionProbe
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.ui.permissions.PermissionGateState
import app.fieldtick.ui.permissions.PermissionLogic
import app.fieldtick.ui.permissions.PermissionStatus
import app.fieldtick.ui.permissions.rememberPermissionGate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runtime permission names. Each is asked just in time through the permission gate (see ui/permissions); the
 * connectedDevice foreground service type is satisfied by the install-time CHANGE_NETWORK_STATE permission, so the
 * simulator needs no Bluetooth permission.
 */
object SurveyPermissions {
    val bluetooth: List<String> = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    /** Notifications: the survey runs without them, but alarms and the ongoing notification stay hidden. */
    val notifications: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    /** Optional: the GPS track and find positions. */
    val location: List<String> = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun bluetoothGranted(context: Context): Boolean = bluetooth.all { granted(context, it) }

    /** Permissions asked at least once (a denial without rationale then means "don't ask again"). Kept across restarts. */
    private val asked = HashSet<String>()
    private var store: app.fieldtick.prefs.KeyValueStore? = null

    /** Loads the remembered answers; call once with any context (the application start does). */
    @Synchronized fun init(context: Context) {
        if (store != null) return
        val prefs = SharedPreferencesKeyValueStore.open(context, PrefsFiles.PERMISSIONS_ASKED)
        store = prefs
        asked += prefs.getStringSet("asked")
    }

    @Synchronized fun markAsked(permissions: Collection<String>) {
        asked += permissions
        store?.edit { putStringSet("asked", HashSet(asked)) }
    }

    @Synchronized fun wasAsked(permission: String): Boolean = permission in asked

    /** True when asking again would not show the system dialog (denied with "don't ask again"). */
    fun permanentlyDenied(activity: Activity?, permission: String): Boolean {
        if (activity == null || granted(activity, permission)) return false
        return wasAsked(permission) && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    /** Opens this app's page in system settings. */
    fun openAppSettings(context: Context) {
        context.startActivitySafely(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
    }
}

/** Starts [intent] from any context, returning false (instead of throwing) when nothing handles it. */
fun Context.startActivitySafely(intent: Intent): Boolean = try {
    if (findActivity() == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: SecurityException) {
    false
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Whether the Bluetooth adapter is on (false when there is none). */
fun Context.bluetoothEnabled(): Boolean =
    runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

/**
 * Runs actions that need a working Bluetooth link: explains and asks for the Bluetooth permission just in time,
 * asks to turn Bluetooth on, then runs the action. When the action starts a survey ([run]'s `startsSurvey`) it
 * also asks once for notifications and, with a real detector, for location (both optional, each only the first
 * time). The simulator needs no permission at all: it runs in the foreground service without Bluetooth.
 * Failures are reported through [onMessage] (snackbar text) with an optional "open settings" action.
 */
@Stable
class BluetoothGate internal constructor(
    private val context: Context,
    private val permissions: PermissionGateState,
    private val requestEnable: () -> Unit,
    private val message: () -> (GateMessage) -> Unit,
) {
    internal var pending: (() -> Unit)? = null

    /**
     * Ensures what [block] needs, then runs it (dropped if the user refuses a required permission). [simulator]
     * means no hardware at all (no Bluetooth, no location question); [needsBluetooth] asks for the Bluetooth
     * permission; [requireAdapter] additionally needs Bluetooth switched on; [startsSurvey] adds the optional
     * notification (and, with real hardware, location) questions.
     */
    fun run(
        requireAdapter: Boolean = true,
        simulator: Boolean = false,
        startsSurvey: Boolean = false,
        needsBluetooth: Boolean = !simulator,
        block: () -> Unit,
    ) {
        val sdk = Build.VERSION.SDK_INT
        val probe = AndroidPermissionProbe(context)
        // Optional permissions are offered once; a plain "no" is respected and never nagged about again.
        val features = PermissionLogic.surveyFeatures(needsBluetooth, simulator, startsSurvey) { PermissionLogic.status(it, sdk, probe) }
        val needAdapter = needsBluetooth && requireAdapter
        if (features.isEmpty()) return if (needAdapter) ensureEnabled(block) else block()
        permissions.ask(*features.toTypedArray()) { out ->
            if (needsBluetooth && !out.has(JitFeature.BLUETOOTH)) {
                message()(if (JitFeature.BLUETOOTH in out.blocked) GateMessage.BluetoothDeniedForever else GateMessage.BluetoothDenied)
                return@ask
            }
            if (JitFeature.LOCATION in features && !out.has(JitFeature.LOCATION)) message()(GateMessage.NoLocation)
            if (needAdapter) ensureEnabled(block) else block()
        }
    }

    /** [run] for starting a survey on [target]: only a Bluetooth detector needs Bluetooth; the simulator needs nothing. */
    fun runFor(target: Target, block: () -> Unit) {
        val bluetooth = target is Target.Ble || target is Target.Spp
        run(requireAdapter = bluetooth, simulator = target is Target.Simulator || target is Target.DriverSimulator,
            startsSurvey = true, needsBluetooth = bluetooth, block = block)
    }

    private fun ensureEnabled(block: () -> Unit) {
        if (context.bluetoothEnabled()) return block()
        pending = block
        requestEnable()
    }

    internal fun onEnableResult() {
        val block = pending
        pending = null
        if (context.bluetoothEnabled()) block?.invoke() else message()(GateMessage.BluetoothOff)
    }
}

enum class GateMessage(val text: Int, val opensSettings: Boolean) {
    BluetoothDenied(R.string.ft_setup_gate_bt_denied, false),
    BluetoothDeniedForever(R.string.ft_setup_gate_bt_denied_forever, true),
    BluetoothOff(R.string.ft_setup_gate_bt_off, false),
    NoLocation(R.string.ft_setup_gate_no_location, false),
}

@Composable
fun rememberBluetoothGate(onMessage: (GateMessage) -> Unit): BluetoothGate {
    val context = LocalContext.current
    val currentOnMessage by rememberUpdatedState(onMessage)
    val holder = remember { arrayOfNulls<BluetoothGate>(1) }
    val permissions = rememberPermissionGate()
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        holder[0]?.onEnableResult()
    }
    return remember(context, permissions) {
        BluetoothGate(
            context = context,
            permissions = permissions,
            requestEnable = {
                @SuppressLint("MissingPermission")
                val ok = runCatching { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.isSuccess
                if (!ok) holder[0]?.onEnableResult()
            },
            message = { currentOnMessage },
        ).also { holder[0] = it }
    }
}

/**
 * Offers the CompanionDeviceManager association for a detector (auto-reconnect when it comes into range,
 * background start), then connects **exactly once** whatever the dialog does (confirm, cancel, error).
 */
@Stable
class CompanionLinker internal constructor(
    private val context: Context,
    private val launch: (IntentSenderRequest) -> Unit,
    private val log: (String) -> Unit,
) {
    private var pendingAddress: String? = null
    private var pendingDone: ((Boolean) -> Unit)? = null

    val supported: Boolean get() = DetectorCompanion.isSupported(context)

    /** Associates (system dialog if needed); [onDone] gets whether the association exists afterwards. Called once. */
    fun associate(address: String, name: String, onDone: (Boolean) -> Unit) {
        val once = AtomicBoolean(false)
        val done: (Boolean) -> Unit = { ok -> if (once.compareAndSet(false, true)) onDone(ok) }
        // A dialog whose result never arrived (activity recreated) must not swallow this request.
        pendingAddress = null
        pendingDone = null
        DetectorCompanion.associate(
            context, address, name,
            onPending = { sender ->
                pendingAddress = address
                pendingDone = done
                runCatching { launch(IntentSenderRequest.Builder(sender).build()) }
                    .onFailure { pendingAddress = null; pendingDone = null; done(false) }
            },
            onDone = { ok ->
                // While the dialog is showing, wait for its result (the user may still be reading it).
                if (pendingAddress == null) done(ok)
            },
        )
    }

    /** [associate], then [connect] once (also when the association failed or was declined). */
    fun associateThenConnect(target: Target.Ble, connect: (Target.Ble) -> Unit) {
        associate(target.address, target.name) { ok ->
            log(if (ok) "detector associated (CompanionDeviceManager)" else "no companion association; plain connection")
            connect(target)
        }
    }

    /** Classic Bluetooth equivalent of [associateThenConnect], using a [BluetoothDeviceFilter]. */
    fun associateClassicThenConnect(target: Target.Spp, connect: (Target.Spp) -> Unit) {
        val once = AtomicBoolean(false)
        val done: (Boolean) -> Unit = { ok ->
            if (once.compareAndSet(false, true)) {
                log(if (ok) "SPP detector associated (CompanionDeviceManager)" else "no companion association; plain SPP connection")
                connect(target)
            }
        }
        pendingAddress = null
        pendingDone = null
        DetectorCompanion.associateClassic(
            context, target.address, target.name,
            onPending = { sender ->
                pendingAddress = target.address
                pendingDone = done
                runCatching { launch(IntentSenderRequest.Builder(sender).build()) }
                    .onFailure { pendingAddress = null; pendingDone = null; done(false) }
            },
            onDone = { ok ->
                if (pendingAddress == null) done(ok)
            },
        )
    }

    internal fun onDialogResult() {
        val address = pendingAddress ?: return
        val done = pendingDone
        pendingAddress = null
        pendingDone = null
        done?.invoke(DetectorCompanion.onDialogResult(context, address))
    }
}

@Composable
fun rememberCompanionLinker(): CompanionLinker {
    val context = LocalContext.current
    val holder = remember { arrayOfNulls<CompanionLinker>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        holder[0]?.onDialogResult()
    }
    return remember(context) {
        CompanionLinker(context, { launcher.launch(it) }, { msg -> runCatching { context.app.graph.session.log(msg) } })
            .also { holder[0] = it }
    }
}

/**
 * Battery-optimisation exemption: Doze may throttle a screen-off survey. Never requested automatically (Play policy
 * on REQUEST_IGNORE_BATTERY_OPTIMIZATIONS): the user opens the system's battery list from a recommendation card
 * during a long survey or from the setup checklist.
 */
object BatteryExemption {
    fun isExempt(context: Context): Boolean =
        runCatching { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
            .getOrDefault(true)

    /** Opens the system's battery optimisation list (no special permission needed); false when no app handles it. */
    fun request(context: Context): Boolean =
        context.startActivitySafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
}
