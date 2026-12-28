package app.fieldtick.ui.pip

import android.app.Activity
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.service.RadiacodeService
import app.fieldtick.live.LivePip
import app.fieldtick.ui.live.LiveViewModel

/**
 * When the app shrinks into a picture-in-picture window on its own (YouTube style): pure, so it is unit-tested.
 *
 * Like a video player that only does it while a video plays, FieldTick only does it while there is something live to
 * watch: a survey runs (connected, connecting or reconnecting to the detector). Everything else (no survey, first-run
 * flow, settings not read yet, the user's switch off, the system's per-app switch off, no PiP on this device) leaves
 * Home as it always was.
 */
object PipPolicy {
    /** The window's shape: room for a status line, the value and a chart, also at the smallest system size. */
    const val ASPECT_WIDTH = 4
    const val ASPECT_HEIGHT = 3

    data class Inputs(
        /** Settings › Display › Picture-in-picture ([app.fieldtick.model.DisplayConfig.pictureInPicture]). */
        val settingOn: Boolean,
        /** The device has the picture-in-picture feature at all (low-RAM phones, some TVs and cars do not). */
        val deviceSupports: Boolean,
        /** The system's per-app "Picture-in-picture" permission (Settings › Apps › Special app access) is allowed. */
        val systemAllows: Boolean,
        /** Settings were read and the first-run flow is done (the shell shows the app, not onboarding). */
        val shellReady: Boolean,
        /** A survey runs: the foreground service is up and the detector is connected or being (re)connected. */
        val surveyRunning: Boolean,
    )

    fun shouldAutoEnter(i: Inputs): Boolean =
        i.settingOn && i.deviceSupports && i.systemAllows && i.shellReady && i.surveyRunning
}

/** The Android side of picture-in-picture for [app.fieldtick.MainActivity]. */
object PipSupport {
    fun deviceSupports(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /**
     * The per-app switch the user can turn off in the system settings. The system would refuse to enter anyway; asking
     * first keeps the activity from announcing an auto-enter it cannot do.
     */
    fun systemAllows(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /**
     * Parameters for [Activity.setPictureInPictureParams]. [autoEnter] makes Home (button or gesture) shrink the app
     * into the window with the system's smooth transition (API 31+, the app's minimum). Seamless resize is off: the
     * window shows its own layout, not a scaled video, so the system cross-fades it while resizing instead of stretching.
     * No source-rect hint: the window shows its own layout, not a part of whatever screen is open, so no region of the
     * full-size screen matches it and a hint would crop the wrong content; the system uses its default transition
     * instead. (Lint's PictureInPictureIssue asks for a hint; it is written for video players.)
     *
     * [actions] are the buttons of the window's menu. With none, the system fills the menu from the app's active media
     * session: the earbud-gesture session of [app.fieldtick.audio.media.HeadsetButtonController], which reports
     * "playing" with play/pause/next/previous, so the window would offer music-player buttons that do nothing useful.
     * Any app action replaces them (WM Shell `PhonePipMenuController.resolveMenuActions`), so the app always passes
     * [muteAction]. Deactivating that session instead would cost the earbud gestures while the window shows.
     */
    fun params(autoEnter: Boolean, actions: List<RemoteAction> = emptyList(), sdk: Int = Build.VERSION.SDK_INT): PictureInPictureParams =
        PictureInPictureParams.Builder()
            .setAspectRatio(Rational(PipPolicy.ASPECT_WIDTH, PipPolicy.ASPECT_HEIGHT))
            .setAutoEnterEnabled(systemAutoEnter(autoEnter, sdk))
            .setSeamlessResizeEnabled(false)
            .setActions(actions)
            .build()

    /**
     * The window's one button, YouTube's pause in FieldTick terms: mute or unmute the survey sounds. The same service
     * command (and the same PendingIntent) as the survey notification's Mute action.
     */
    fun muteAction(context: Context, muted: Boolean): RemoteAction {
        val label = context.getString(if (muted) R.string.ft_notif_unmute else R.string.ft_notif_mute)
        val toggle = PendingIntent.getService(
            context, MUTE_REQUEST_CODE,
            Intent(context, RadiacodeService::class.java).setAction(RadiacodeService.ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(context, if (muted) R.drawable.ic_pip_volume_off else R.drawable.ic_pip_volume_up)
        return RemoteAction(icon, label, label, toggle)
    }

    /** RadiacodeService's notification uses 4 for the same mute intent: one PendingIntent for both. */
    private const val MUTE_REQUEST_CODE = 4

    /**
     * Intent flags for an activity the app starts itself while auto-enter is [armed], so that only Home and Recents
     * shrink the app into the window, not the app's own launches.
     *
     * Android 13+ auto-enters while pausing only when the launch is "user leaving" and switches to another task
     * (`TaskFragment.startPausing`: `userLeaving && … && supportsEnterPipOnTaskSwitch`). Every `startActivity` counts as
     * user leaving unless it carries [Intent.FLAG_ACTIVITY_NO_USER_ACTION], so a launch into another task (the system
     * settings behind "Fix", a browser, a navigation app, a share target: the app adds NEW_TASK to many of these) would
     * shrink FieldTick. An activity in FieldTick's own task (car mode) never did. The flag drops only that hint (and
     * `onUserLeaveHint`, which the app does not use).
     *
     * Not on Android 12L and older ([sdk] < 33): 12L auto-enters on *any* launch that is not user leaving (its check
     * lacks the `userLeaving &&`), so the flag would shrink the app on every launch, car mode included; 12 auto-enters
     * on a task switch whatever the flag says. Nothing is added while auto-enter is off.
     */
    /**
     * The system's own auto-enter is used from Android 13 only. On 12 and 12L it also fires on the app's own launches into
     * another task (the settings behind "Fix", a navigation app, a share target) and no launch flag prevents that, so
     * there the activity enters picture-in-picture itself on Home ([enterOnUserLeave]).
     */
    fun systemAutoEnter(autoEnter: Boolean, sdk: Int = Build.VERSION.SDK_INT): Boolean =
        autoEnter && sdk >= Build.VERSION_CODES.TIRAMISU

    /**
     * Android 12/12L: enter picture-in-picture from `onUserLeaveHint` (Home, Recents) while auto-enter is [armed], but not
     * when the hint comes from one of the app's own launches ([ownLaunch]), which the system reports as user leaving too.
     */
    fun enterOnUserLeave(armed: Boolean, ownLaunch: Boolean, sdk: Int = Build.VERSION.SDK_INT): Boolean =
        armed && !ownLaunch && sdk < Build.VERSION_CODES.TIRAMISU

    fun launchFlags(flags: Int, armed: Boolean, sdk: Int = Build.VERSION.SDK_INT): Int =
        if (armed && sdk >= Build.VERSION_CODES.TIRAMISU) flags or Intent.FLAG_ACTIVITY_NO_USER_ACTION else flags
}

/** True while the hosting activity is shown in a picture-in-picture window. */
@Composable
fun rememberInPictureInPicture(): Boolean {
    val activity = LocalActivity.current as? ComponentActivity ?: return false
    var inPip by remember(activity) { mutableStateOf(activity.isInPictureInPictureMode) }
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode }
        activity.addOnPictureInPictureModeChangedListener(listener)
        // The mode may have changed between the first composition and this effect.
        inPip = activity.isInPictureInPictureMode
        onDispose { activity.removeOnPictureInPictureModeChangedListener(listener) }
    }
    return inPip
}

/**
 * What the picture-in-picture window shows: the live reading from its own [LiveViewModel] (the Live tab's one belongs to
 * its page, which is not composed while the window is small).
 */
@Composable
fun LivePipRoute(modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val vm: LiveViewModel = viewModel(key = "picture-in-picture", factory = LiveViewModel.factory(app))
    val state by vm.state.collectAsStateWithLifecycle()
    LivePip(state, modifier.semantics { testTag = "live_pip" })
}

/**
 * Keeps the window's [LiveViewModel] subscribed while a survey runs, so the window's first frame (and the system's entry
 * snapshot) already shows the current reading and alarm colours instead of the model's empty start state. Call it on
 * every composition of the shell while a survey runs, outside the picture-in-picture switch; [LivePipRoute] then uses
 * the same model (same key, the activity's store).
 */
@Composable
fun PipLiveWarmUp() {
    val app = LocalContext.current.app
    val vm: LiveViewModel = viewModel(key = "picture-in-picture", factory = LiveViewModel.factory(app))
    vm.state.collectAsStateWithLifecycle()
}
