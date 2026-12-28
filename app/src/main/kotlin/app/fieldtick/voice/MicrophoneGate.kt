package app.fieldtick.voice

import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.findActivity
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.ui.permissions.rememberPermissionGate

/** What the user should be told when the microphone is not available to a voice note. */
enum class MicrophoneMessage {
    /** Denied once: explain why the microphone is needed (the next tap asks again). */
    NEEDED,

    /** Denied for good ("don't ask again"): only the system settings can turn it on. */
    BLOCKED,

    /** Just allowed: recording does not start by itself, the user taps record again (a recorder must never appear unprompted). */
    ALLOWED,
}

/**
 * Runs a recording action once the microphone permission is there. Nothing is asked until the user actually taps
 * record, and the first grant does not start the take: the user taps record again. A denial is explained, and after a permanent denial the message offers the app's settings page.
 * Pure logic over lambdas so the flow is unit tested; [rememberMicrophoneGate] wires it to Android.
 */
class MicrophoneGate(
    private val isGranted: () -> Boolean,
    private val isPermanentlyDenied: () -> Boolean,
    private val markAsked: () -> Unit,
    private val launchRequest: () -> Unit,
    private val notify: (MicrophoneMessage) -> Unit,
) {
    private var pending: (() -> Unit)? = null

    fun run(block: () -> Unit) {
        when {
            isGranted() -> block()
            isPermanentlyDenied() -> notify(MicrophoneMessage.BLOCKED)
            else -> {
                pending = block
                markAsked()
                launchRequest()
            }
        }
    }

    /** The system dialog's answer. A grant only says so (the user taps record again); a denial explains. */
    fun onResult(granted: Boolean) {
        val hadPending = pending != null
        pending = null
        if (granted) { if (hadPending) notify(MicrophoneMessage.ALLOWED) } else notify(if (isPermanentlyDenied()) MicrophoneMessage.BLOCKED else MicrophoneMessage.NEEDED)
    }
}

/** A [MicrophoneGate] over the Android runtime permission; [onMessage] shows the explanation (a snackbar). */
@Composable
fun rememberMicrophoneGate(onMessage: (MicrophoneMessage) -> Unit): MicrophoneGate {
    val context = LocalContext.current
    val message by rememberUpdatedState(onMessage)
    val jit = rememberPermissionGate()
    val gateRef = remember { arrayOfNulls<MicrophoneGate>(1) }
    return remember(context, jit) {
        MicrophoneGate(
            isGranted = { SurveyPermissions.granted(context, Manifest.permission.RECORD_AUDIO) },
            isPermanentlyDenied = { SurveyPermissions.permanentlyDenied(context.findActivity(), Manifest.permission.RECORD_AUDIO) },
            // The permission gate marks it asked itself, right before the system dialog (not when only the sheet shows).
            markAsked = {},
            launchRequest = { jit.ask(JitFeature.MICROPHONE) { gateRef[0]?.onResult(it.has(JitFeature.MICROPHONE)) } },
            notify = { message(it) },
        ).also { gateRef[0] = it }
    }
}

/** Opens this app's system settings page (where the microphone permission can be turned on). */
fun openMicrophoneSettings(context: android.content.Context) = SurveyPermissions.openAppSettings(context)
