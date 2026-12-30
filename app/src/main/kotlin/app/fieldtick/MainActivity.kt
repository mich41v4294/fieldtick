package app.fieldtick

import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.permissions.PermissionWatch
import android.Manifest
import app.fieldtick.ui.map.NavKind
import app.fieldtick.ui.map.MapFocus
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import app.fieldtick.engine.AudioProblem
import app.fieldtick.importer.IntentUriExtractor
import app.fieldtick.qr.FindLink
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target
import app.fieldtick.session.autoResumeAllowed
import app.fieldtick.ui.group.GroupFindIntents
import app.fieldtick.ui.group.GroupIntents
import app.fieldtick.ui.location.LocationIntents
import app.fieldtick.ui.shell.AppRequest
import app.fieldtick.ui.shell.FieldTickAppRoot
import app.fieldtick.ui.shell.ShellViewModel
import app.fieldtick.ui.pip.PipParamsController
import app.fieldtick.ui.pip.PipPolicy
import app.fieldtick.ui.pip.PipSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The single activity. Hosts [FieldTickAppRoot]; translates intents (notification taps, "Enable audio")
 * into [AppRequest]s; resumes the remembered detector on a cold start; shrinks into a picture-in-picture window
 * on Home while a survey runs (see [PipPolicy]).
 */
class MainActivity : ComponentActivity() {

    private val shell: ShellViewModel by viewModels { ShellViewModel.factory(app) }
    private val requests = Channel<AppRequest>(Channel.BUFFERED)

    /** The system's per-app picture-in-picture switch; read again on every resume (the user may have changed it). */
    private val pipAllowedBySystem = MutableStateFlow(false)

    /** Auto-enter wiring; also tells [startActivityForResult] whether auto-enter is armed. Null until [onCreate]. */
    internal var pip: PipParamsController? = null
        private set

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
        keepPictureInPictureParamsCurrent()
        // Once per process — also after process death, when the activity comes back with saved state.
        if (!app.resumeAttempted) {
            app.resumeAttempted = true
            resumeRememberedDetector()
            countAppStart()
        }
    }

    override fun onResume() {
        super.onResume()
        ownLaunch = false
        // A permission can be turned off in the system settings while the app is away: look again, so Live can say so.
        PermissionWatch.refresh(this)
        pipAllowedBySystem.value = PipSupport.systemAllows(this)
        // A survey started in the background (CDM presence, restart) waits for a visible moment to start audio:
        // opening the app is that moment.
        val s = app.graph.state.value
        // So is a dead audio output (the engine restarts it then).
        if (s.isRunning && (s.audio.backgroundAudioBlocked || s.health.audio == AudioProblem.OUTPUT_DEAD)) {
            app.graph.commands.enableAudio()
        }
    }

    /** Hardware-keyboard shortcuts for the system's shortcut helper (Meta + /): tab switching and back (see `shellKeyboardShortcuts`). */
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        val tabs = listOf(R.string.ft_tab_live, R.string.ft_tab_map, R.string.ft_tab_records, R.string.ft_tab_spectrum, R.string.ft_tab_settings)
        val shortcuts = tabs.mapIndexed { i, label -> KeyboardShortcutInfo(getString(label), KeyEvent.KEYCODE_1 + i, KeyEvent.META_CTRL_ON) } +
            KeyboardShortcutInfo(getString(R.string.ft_shortcut_back), KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_ALT_ON)
        data += KeyboardShortcutGroup(getString(R.string.ft_shortcuts_group), shortcuts)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // A friend's find (group notification): the find is looked up in the group state, extras are only an id.
        GroupFindIntents.parse(intent)?.let { (uuid, navigate) ->
            requests.trySend(AppRequest.OpenGroupFind(uuid, navigate))
            return
        }
        // "A friend started an outing" (group notification): open that group.
        GroupIntents.parseOpenGroup(intent)?.let { id ->
            requests.trySend(AppRequest.OpenGroup(id))
            return
        }
        // "Enable audio" from the survey notification: the activity is visible now, so audio may start.
        if (intent.action == RadiacodeService.ACTION_ENABLE_AUDIO) app.graph.commands.enableAudio()
        if (intent.action == RadiacodeService.ACTION_ENABLE_AUDIO || intent.getStringExtra(EXTRA_OPEN) == OPEN_LIVE) {
            requests.trySend(AppRequest.OpenLive)
            return
        }
        // "Navigate to" a spot of a drive (from the car screen's summary).
        if (intent.action == ACTION_NAVIGATE_SPOT) {
            val lat = intent.getDoubleExtra(EXTRA_LAT, Double.NaN)
            val lon = intent.getDoubleExtra(EXTRA_LON, Double.NaN)
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty().take(60)
                requests.trySend(AppRequest.NavigateTo(MapFocus.Target(
                    lat, lon, name, kind = NavKind.REVISIT_SPOT,
                    spotWallMs = intent.getLongExtra(EXTRA_WALL_MS, 0L).takeIf { it > 0L },
                )))
            }
            return
        }
        // Launcher quick action "Scan label".
        if (intent.action == ACTION_SCAN_LABEL) {
            requests.trySend(AppRequest.OpenScanLabel)
            return
        }
        // A scanned/tapped sample-label link: never an import. Validated strictly; anything else is dropped.
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme.equals(FindLink.SCHEME, ignoreCase = true)) {
            FindLink.parse(intent.dataString)?.let { requests.trySend(AppRequest.OpenFindLink(it)) }
            return
        }
        // A location from another app (geo: link, GeoShare, shared Google Maps / Mapy.cz text): never an import.
        LocationIntents.resultOf(intent)?.let {
            requests.trySend(AppRequest.OpenLocation(it))
            return
        }
        // From another app: URIs that point back into FieldTick's own storage are dropped (the app would read them with its own rights).
        val incoming = IntentUriExtractor.extract(intent, ownPackage = packageName)
        if (incoming.isNotEmpty()) {
            // Persisted in AppGraph so cold-start shares survive until onboarding finishes.
            app.graph.pendingImportUris.value = incoming
            requests.trySend(AppRequest.OpenImport)
        }
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            // The UsbDevice extra is not trusted (any app can send this to the exported activity): read UsbManager instead.
            app.graph.usbMonitor.onAttachIntent()
            requests.trySend(AppRequest.OpenLive)
        }
    }

    /**
     * Keeps the picture-in-picture parameters in step with the survey: auto-enter (Home shrinks the app into the window,
     * as a video player does while it plays) is on only while [PipPolicy] says so. Closing the window only finishes this
     * activity, like swiping the app away: the survey runs in [RadiacodeService], which does not stop with the task.
     */
    private fun keepPictureInPictureParamsCurrent() {
        pipAllowedBySystem.value = PipSupport.systemAllows(this)
        val controller = PipParamsController(
            shell = shell.state,
            surveyRunning = app.graph.state.map { it.isRunning },
            systemAllows = pipAllowedBySystem,
            // Without the feature the system never enters picture-in-picture; there is nothing to keep in step.
            deviceSupports = PipSupport.deviceSupports(this),
            apply = { autoEnter, muted ->
                setPictureInPictureParams(PipSupport.params(autoEnter, listOf(PipSupport.muteAction(this, muted))))
            },
            log = { app.graph.session.log(it) },
            muted = app.graph.state.map { it.audio.muted },
        )
        pip = controller
        lifecycleScope.launch { controller.run() }
    }

    /**
     * Every activity this one starts (`startActivity`, the ActivityResult launchers) passes here. While auto-enter is
     * armed, the launch is marked as not the user leaving, so another app or the system settings (behind "Fix") open
     * without shrinking FieldTick into picture-in-picture; only Home and Recents do that (see [PipSupport.launchFlags]).
     */
    @Deprecated("Deprecated in ComponentActivity; overridden only to mark launches, see the KDoc")
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        ownLaunch = true
        val flags = PipSupport.launchFlags(intent.flags, pip?.armed == true)
        val marked = if (flags == intent.flags) intent else Intent(intent).setFlags(flags)
        super.startActivityForResult(marked, requestCode, options)
    }

    /**
     * Launches through an IntentSender (the companion-device chooser of the Connect flow, `StartIntentSenderForResult`)
     * do not pass [startActivityForResult]: mark them the same way.
     */
    @Deprecated("Deprecated in ComponentActivity; overridden only to mark launches, see startActivityForResult")
    @Suppress("DEPRECATION")
    override fun startIntentSenderForResult(
        intent: IntentSender,
        requestCode: Int,
        fillInIntent: Intent?,
        flagsMask: Int,
        flagsValues: Int,
        extraFlags: Int,
        options: Bundle?,
    ) {
        ownLaunch = true
        val add = PipSupport.launchFlags(0, pip?.armed == true)
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask or add, flagsValues or add, extraFlags, options)
    }

    /** One of this activity's own launches is under way (reset when the activity is back in front). */
    private var ownLaunch = false

    /** Android 12/12L: Home while a survey runs shrinks the app here (see [PipSupport.systemAutoEnter]). */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (PipSupport.enterOnUserLeave(pip?.armed == true, ownLaunch)) {
            runCatching { enterPictureInPictureMode(PipSupport.params(autoEnter = false, listOf(PipSupport.muteAction(this, app.graph.state.value.audio.muted)))) }
                .onFailure { app.graph.session.log("picture-in-picture: ${it.message}") }
        }
    }

    /** Counts a launch for the one-time "Found a problem? Report it on GitHub" tip (shown from the third start). */
    private fun countAppStart() {
        lifecycleScope.launch {
            runCatchingCancellable { app.graph.uiPrefs.update { it.copy(appStarts = minOf(it.appStarts + 1, 99)) } }
        }
    }

    /** Cold start: reconnect to the remembered detector (not after "Release detector"), reading prefs off the main thread. */
    private fun resumeRememberedDetector() {
        lifecycleScope.launch {
            val target = withContext(Dispatchers.IO) { if (app.autoResume) app.savedTarget() else null } ?: return@launch
            // A remembered driver simulator is only offered while developer mode is on: never
            // resurrect it after developer mode was turned off (read the pref authoritatively).
            val developerMode = if (target is Target.DriverSimulator) {
                runCatchingCancellable { app.graph.uiPrefs.current().developerMode }.getOrDefault(false)
            } else {
                true
            }
            if (!target.autoResumeAllowed(developerMode)) {
                app.graph.session.log("auto-resume skipped: remembered driver simulator, developer mode is off")
                return@launch
            }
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

        /** Static launcher shortcut (res/xml/shortcuts.xml): open the QR label scanner. */
        const val ACTION_SCAN_LABEL = "app.fieldtick.action.SCAN_LABEL"
        const val OPEN_LIVE = "live"

        /** Car screen's summary: guide to a spot of the drive (extras [EXTRA_LAT], [EXTRA_LON], [EXTRA_NAME]). */
        const val ACTION_NAVIGATE_SPOT = "app.fieldtick.action.NAVIGATE_SPOT"
        const val EXTRA_LAT = "app.fieldtick.LAT"
        const val EXTRA_LON = "app.fieldtick.LON"
        const val EXTRA_NAME = "app.fieldtick.NAME"
        /** When the spot was marked (epoch ms); shown as "Spot marked while driving · 14:32". */
        const val EXTRA_WALL_MS = "app.fieldtick.WALL_MS"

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
