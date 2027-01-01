package app.fieldtick.ui.permissions

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtTone
import app.fieldtick.group.transport.nearby.NearbyPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Permissions that were granted once and have been turned off since (in the system settings, while FieldTick was in the
 * background or not running). The app never asks again on its own (permissions are requested just in time), so without this
 * the user would only find out when something quietly stopped working. Pure logic, unit tested.
 *
 * Android ends the process when a permission is revoked, so the state lives in the preferences: the features that were
 * granted at the last look, and the ones found revoked and not yet fixed or dismissed.
 */
object PermissionRevocation {
    /** The features a revocation is reported for, most important first (also the order they are named in). */
    val watched: List<JitFeature> = listOf(
        JitFeature.LOCATION, JitFeature.NOTIFICATIONS, JitFeature.BLUETOOTH, JitFeature.NEARBY, JitFeature.MICROPHONE, JitFeature.CAMERA,
    )

    data class Snapshot(val granted: Set<JitFeature> = emptySet(), val revoked: Set<JitFeature> = emptySet())

    /**
     * What is known after looking at the permissions again. A feature is "revoked" only if it was granted at the last look and
     * is not now; one that was never granted (the user said no, or was never asked) is not reported, and one that is granted
     * again is no longer revoked.
     */
    fun update(previous: Snapshot, status: (JitFeature) -> PermissionStatus): Snapshot {
        val granted = watched.filter { status(it) == PermissionStatus.GRANTED }.toSet()
        val revoked = (previous.revoked + (previous.granted - granted)) - granted
        return Snapshot(granted, revoked)
    }

    /**
     * The features to name, in [watched] order. Bluetooth and "nearby devices" are one switch in the system settings: when
     * both are gone only the Bluetooth one is named (it is the one that stops the detector).
     */
    fun toReport(revoked: Set<JitFeature>): List<JitFeature> =
        watched.filter { it in revoked && !(it == JitFeature.NEARBY && JitFeature.BLUETOOTH in revoked) }
}

/** The persisted snapshot and the state the Live tab reads. */
object PermissionWatch {
    private const val KEY_GRANTED = "revocation_granted"
    private const val KEY_REVOKED = "revocation_revoked"

    private val _revoked = MutableStateFlow<Set<JitFeature>>(emptySet())

    /** Permissions found turned off since the last look and not yet fixed or dismissed. */
    val revoked: StateFlow<Set<JitFeature>> = _revoked.asStateFlow()

    private fun read(context: Context, key: String): Set<JitFeature> =
        SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).getStringSet(key)
            .mapNotNull { n -> JitFeature.entries.firstOrNull { it.name == n } }.toSet()

    private fun write(context: Context, snapshot: PermissionRevocation.Snapshot) {
        SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).edit {
            putStringSet(KEY_GRANTED, snapshot.granted.map { it.name }.toSet())
            putStringSet(KEY_REVOKED, snapshot.revoked.map { it.name }.toSet())
        }
    }

    /** Looks at the system's permission state now (call whenever the app comes to the front) and publishes what was revoked. */
    @Synchronized
    fun refresh(context: Context) {
        val appContext = context.applicationContext
        val probe = AndroidPermissionProbe(appContext)
        val sdk = Build.VERSION.SDK_INT
        val next = PermissionRevocation.update(
            PermissionRevocation.Snapshot(read(appContext, KEY_GRANTED), read(appContext, KEY_REVOKED)),
        ) { PermissionLogic.status(it, sdk, probe) { s -> NearbyPermissions.required(s) } }
        write(appContext, next)
        _revoked.value = next.revoked
    }

    /**
     * [refresh] on an IO thread, for callers on the main thread (the first read of the preferences file hits the disk).
     * The result reaches [revoked] a moment later; the refreshes run one after the other.
     */
    fun refreshAsync(context: Context) {
        val appContext = context.applicationContext
        appContext.app.graph.appScope.launch(Dispatchers.IO) { refresh(appContext) }
    }

    /** [dismiss] on an IO thread, for callers on the main thread. */
    fun dismissAsync(context: Context, features: Set<JitFeature>) {
        val appContext = context.applicationContext
        appContext.app.graph.appScope.launch(Dispatchers.IO) { dismiss(appContext, features) }
    }

    /** The user closed the notice: those features are not reported again until they are granted and turned off once more. */
    @Synchronized
    fun dismiss(context: Context, features: Set<JitFeature>) {
        val appContext = context.applicationContext
        val snapshot = PermissionRevocation.Snapshot(read(appContext, KEY_GRANTED), read(appContext, KEY_REVOKED) - features)
        write(appContext, snapshot)
        _revoked.value = snapshot.revoked
    }

    /** For tests. */
    internal fun reset() {
        _revoked.value = emptySet()
    }
}

/**
 * The "access was turned off" card for the Live tab's notice column (`LocalLiveRecommendation`), or null while nothing was
 * revoked. One card for everything revoked; "Fix" goes through the permission gate: the system dialog while Android still
 * asks, the app's page in the system settings once it does not.
 */
@Composable
fun rememberPermissionRevokedNotice(gate: PermissionGateState): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val revoked by PermissionWatch.revoked.collectAsStateWithLifecycle()
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    // Back from the system settings (or the system dialog): look again, so a granted permission clears the card.
    LifecycleResumeEffect(Unit) {
        PermissionWatch.refreshAsync(context)
        onPauseOrDispose { }
    }
    val features = PermissionRevocation.toReport(revoked)
    if (features.isEmpty()) return null
    val running = survey.isRunning
    val all = revoked
    return {
        PermissionRevokedCard(
            features, surveyRunning = running,
            onFix = { gate.ask(*features.toTypedArray()) { PermissionWatch.refreshAsync(context) } },
            onDismiss = { PermissionWatch.dismissAsync(context, all) },
        )
    }
}

/** The card itself: one message for what was turned off, a "Fix" pill and a dismiss button. */
@Composable
internal fun PermissionRevokedCard(features: List<JitFeature>, surveyRunning: Boolean, onFix: () -> Unit, onDismiss: () -> Unit) {
    val names = features.map { stringResource(it.text().title) }
    val message = if (features.size == 1) {
        stringResource(
            when (features.single()) {
                JitFeature.LOCATION -> if (surveyRunning) R.string.jit_revoked_location_running else R.string.jit_revoked_location
                JitFeature.NOTIFICATIONS -> R.string.jit_revoked_notifications
                JitFeature.BLUETOOTH -> R.string.jit_revoked_bluetooth
                JitFeature.NEARBY -> R.string.jit_revoked_nearby
                JitFeature.MICROPHONE -> R.string.jit_revoked_microphone
                JitFeature.CAMERA -> R.string.jit_revoked_camera
            },
        )
    } else {
        stringResource(R.string.jit_revoked_several, names.joinToString(", "))
    }
    FtBanner(
        message = message,
        title = stringResource(R.string.jit_revoked_title),
        tone = FtTone.Warn,
        icon = Icons.Rounded.Block,
        actionLabel = stringResource(R.string.jit_revoked_fix),
        onAction = onFix,
        onDismiss = onDismiss,
    )
}
