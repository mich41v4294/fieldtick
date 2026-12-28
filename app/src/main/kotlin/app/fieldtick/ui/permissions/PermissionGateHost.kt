@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.permissions

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.fieldtick.R
import app.fieldtick.designsystem.FtAction
import app.fieldtick.designsystem.FtButtonKind
import app.fieldtick.designsystem.FtButtonRow
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.findActivity
import app.fieldtick.group.transport.nearby.NearbyPermissions

/** Icon, title, why and settings-denied text of a [JitFeature]. Shared by the sheet and the onboarding explainer. */
internal data class JitFeatureText(
    val icon: ImageVector,
    @StringRes val title: Int,
    @StringRes val why: Int,
    @StringRes val blocked: Int,
)

internal fun JitFeature.text(): JitFeatureText = when (this) {
    JitFeature.BLUETOOTH -> JitFeatureText(Icons.Rounded.Bluetooth, R.string.jit_bluetooth_title, R.string.jit_bluetooth_why, R.string.jit_bluetooth_blocked)
    JitFeature.LOCATION -> JitFeatureText(Icons.Rounded.LocationOn, R.string.jit_location_title, R.string.jit_location_why, R.string.jit_location_blocked)
    JitFeature.NOTIFICATIONS -> JitFeatureText(Icons.Rounded.Notifications, R.string.jit_notifications_title, R.string.jit_notifications_why, R.string.jit_notifications_blocked)
    JitFeature.NEARBY -> JitFeatureText(Icons.Rounded.Devices, R.string.jit_nearby_title, R.string.jit_nearby_why, R.string.jit_nearby_blocked)
    JitFeature.MICROPHONE -> JitFeatureText(Icons.Rounded.Mic, R.string.jit_microphone_title, R.string.jit_microphone_why, R.string.jit_microphone_blocked)
    JitFeature.CAMERA -> JitFeatureText(Icons.Rounded.CameraAlt, R.string.jit_camera_title, R.string.jit_camera_why, R.string.jit_camera_blocked)
}

/** The sheet currently on screen. */
internal sealed interface Sheet {
    data class Explain(val features: List<JitFeature>, val blocked: List<JitFeature>, val onContinue: () -> Unit, val onNotNow: () -> Unit) : Sheet
    data class Blocked(val features: List<JitFeature>, val onOpenSettings: () -> Unit, val onNotNow: () -> Unit) : Sheet
}

/** Android implementation of [PermissionProbe]: the system state plus the remembered "asked" answers. */
internal class AndroidPermissionProbe(private val context: Context) : PermissionProbe {
    override fun granted(permission: String) = SurveyPermissions.granted(context, permission)
    override fun asked(permission: String) = SurveyPermissions.wasAsked(permission)
    override fun rationaleAllowed(permission: String): Boolean {
        val activity = context.findActivity() ?: return false
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }
}

/** Holds the sheet state and the gate; the composable [rememberPermissionGate] renders the sheet. */
@Stable
class PermissionGateState internal constructor() {
    internal var sheet by mutableStateOf<Sheet?>(null)
    lateinit var gate: PermissionGate
        internal set

    /** Asks for [features] just in time (explanation first) and reports the outcome; granted features run [onResult] at once. */
    fun ask(vararg features: JitFeature, onResult: (PermissionOutcome) -> Unit) = gate.ask(features.toList(), onResult)

    /** Runs [block] once [feature] is granted; a refusal is dropped (the caller explains with [deniedMessage]). */
    fun require(feature: JitFeature, onDenied: (PermissionOutcome) -> Unit = {}, block: () -> Unit) =
        gate.ask(listOf(feature)) { if (it.has(feature)) block() else onDenied(it) }
}

@Composable
fun rememberPermissionGate(): PermissionGateState {
    val context = LocalContext.current
    val state = remember { PermissionGateState() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { state.gate.onSystemResult() }
    remember(context, state) {
        SurveyPermissions.init(context)
        state.gate = PermissionGate(
            sdk = Build.VERSION.SDK_INT,
            probe = AndroidPermissionProbe(context),
            ui = object : PermissionUi {
                override fun explain(features: List<JitFeature>, blocked: List<JitFeature>, onContinue: () -> Unit, onNotNow: () -> Unit) {
                    state.sheet = Sheet.Explain(features, blocked, onContinue, onNotNow)
                }

                override fun explainBlocked(features: List<JitFeature>, onOpenSettings: () -> Unit, onNotNow: () -> Unit) {
                    state.sheet = Sheet.Blocked(features, onOpenSettings, onNotNow)
                }

                override fun launch(permissions: List<String>) {
                    state.sheet = null
                    runCatching { launcher.launch(permissions.toTypedArray()) }.onFailure { state.gate.onSystemResult() }
                }

                override fun openSettings() {
                    state.sheet = null
                    SurveyPermissions.openAppSettings(context)
                }

                override fun markAsked(permissions: Collection<String>) = SurveyPermissions.markAsked(permissions)
            },
            // Group mode: Nearby's own permissions plus, on Android 17, the local network one the LAN transport (Wi-Fi, hotspot)
            // needs. Same "Nearby devices" group, so one system dialog; without it a phone hotspot found nobody (design 3.3).
            nearby = { PermissionLogic.groupNearby(it) { s -> NearbyPermissions.required(s) } },
        )
        true // remember() must not return Unit
    }
    when (val s = state.sheet) {
        is Sheet.Explain -> PermissionSheet(
            blockedMode = false, features = s.features, blockedFeatures = s.blocked,
            confirm = s.onContinue, dismiss = { state.sheet = null; s.onNotNow() },
        )
        is Sheet.Blocked -> PermissionSheet(
            blockedMode = true, features = s.features, blockedFeatures = emptyList(),
            confirm = s.onOpenSettings, dismiss = { state.sheet = null; s.onNotNow() },
        )
        null -> Unit
    }
    return state
}

@Composable
private fun PermissionSheet(
    blockedMode: Boolean,
    features: List<JitFeature>,
    blockedFeatures: List<JitFeature>,
    confirm: () -> Unit,
    dismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
        // The actions stay pinned below the scrolling explanation, so they are reachable at any font size.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Text(
                stringResource(if (blockedMode) R.string.jit_blocked_title else R.string.jit_sheet_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(if (blockedMode) R.string.jit_blocked_intro else R.string.jit_sheet_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(16.dp))
            FtRowGroup {
                features.forEach { f ->
                    val t = f.text()
                    row { shapes ->
                        FtContentRow(
                            shapes = shapes,
                            leading = { FtRowIcon(t.icon) },
                            supporting = { Text(stringResource(if (blockedMode) t.blocked else t.why)) },
                            title = { Text(stringResource(t.title)) },
                        )
                    }
                }
            }
            if (blockedFeatures.isNotEmpty()) {
                // Mixed request: the rest can still be allowed, these need the settings page.
                Spacer(Modifier.size(12.dp))
                FtRowGroup {
                    blockedFeatures.forEach { f ->
                        val t = f.text()
                        row { shapes ->
                            FtContentRow(
                                shapes = shapes,
                                leading = { FtRowIcon(t.icon) },
                                supporting = { Text(stringResource(t.blocked)) },
                                title = { Text(stringResource(t.title)) },
                            )
                        }
                    }
                }
            }
        }
            Spacer(Modifier.size(20.dp))
            FtButtonRow(
                actions = listOf(
                    FtAction(
                        stringResource(if (blockedMode) R.string.jit_open_settings else R.string.jit_continue),
                        confirm, FtButtonKind.Filled,
                    ),
                    FtAction(stringResource(R.string.jit_not_now), dismiss, FtButtonKind.Text),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
