@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Forest
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Masks
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.ftCpsCompareNote
import app.fieldtick.settings.PermissionsActions
import app.fieldtick.settings.PermissionsUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.SetupItemState
import app.fieldtick.settings.SetupStatus
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.designsystem.FtShapeIcon
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.designsystem.FtTonalButton

/** Items that FieldTick can't work without; the rest are recommended. */
val RequiredSetupItems: Set<SetupItem> = setOf(SetupItem.BLUETOOTH, SetupItem.NOTIFICATIONS)

// ---------------------------------------------------------------------------------------------
// Setup checklist
// ---------------------------------------------------------------------------------------------

/**
 * Step-by-step checklist with status and a fix button per item. Used from settings
 * ([showBack] = true) and as the last onboarding step ([onContinue] set).
 */
@Composable
fun PermissionsScreen(
    state: PermissionsUiState,
    actions: PermissionsActions,
    modifier: Modifier = Modifier,
    showBack: Boolean = true,
    onContinue: (() -> Unit)? = null,
) {
    val done = state.items.count { it.status == SetupStatus.OK }
    val total = state.items.size
    val requiredMissing = state.items.any { it.item in RequiredSetupItems && it.status == SetupStatus.NEEDS_ACTION }
    SettingsScaffold(
        title = stringResource(R.string.setup_title),
        onBack = if (showBack) actions::onBack else null,
        modifier = modifier,
        bottomBar = {
            if (onContinue != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    // Caption above a full-width button: beside it the hint was squeezed into a one-word-wide column at large font sizes.
                    Column(
                        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (requiredMissing) stringResource(R.string.setup_required_missing) else stringResource(R.string.setup_later_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FtPrimaryButton(onClick = onContinue, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_finish)) }
                    }
                }
            }
        },
    ) {
        block("progress", topPadding = false) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    pluralStringResource(R.plurals.setup_progress, total, done, total),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.size(8.dp))
                LinearWavyProgressIndicator(progress = { if (total == 0) 1f else done / total.toFloat() }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.setup_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val required = state.items.filter { it.item in RequiredSetupItems }
        val recommended = state.items.filter { it.item !in RequiredSetupItems }
        if (required.isNotEmpty()) {
            group("required", header = { stringResource(R.string.setup_required_header) }) {
                required.forEach { s -> row { SetupRow(it, s, actions) } }
            }
        }
        if (recommended.isNotEmpty()) {
            group("recommended", header = { stringResource(R.string.setup_recommended_header) }) {
                recommended.forEach { s -> row { SetupRow(it, s, actions) } }
            }
        }
        block("refresh") {
            FtTonalButton(onClick = actions::onRefresh) { Text(stringResource(R.string.setup_refresh)) }
        }
    }
}

@Composable
private fun SetupRow(shapes: androidx.compose.material3.ListItemShapes, s: SetupItemState, actions: PermissionsActions) {
    val cs = MaterialTheme.colorScheme
    val (statusIcon, tint, statusText) = when (s.status) {
        SetupStatus.OK -> Triple(Icons.Rounded.CheckCircle, cs.primary, stringResource(R.string.setup_status_ok))
        SetupStatus.NEEDS_ACTION -> Triple(Icons.Rounded.Error, cs.error, stringResource(R.string.setup_status_needed))
        SetupStatus.RECOMMENDED -> Triple(Icons.Rounded.Warning, cs.tertiary, stringResource(R.string.setup_status_recommended))
        SetupStatus.UNKNOWN -> Triple(Icons.AutoMirrored.Rounded.HelpOutline, cs.onSurfaceVariant, stringResource(R.string.setup_status_unknown))
    }
    SegmentedListItem(
        shapes = shapes,
        leadingContent = {
            FtShapeIcon(
                setupIcon(s.item),
                (if (s.status == SetupStatus.OK) MaterialShapes.Cookie9Sided else MaterialShapes.Square).toShape(),
                if (s.status == SetupStatus.OK) cs.primaryContainer else cs.surfaceContainerHighest,
                if (s.status == SetupStatus.OK) cs.onPrimaryContainer else cs.onSurfaceVariant,
            )
        },
        verticalAlignment = Alignment.Top,
        supportingContent = {
            Column {
                val tts = s.tts
                if (tts != null) {
                    // Same text and buttons as Settings › Sound.
                    Text(TtsGuidanceText.full(tts, guidanceResources()))
                    if (TtsGuidanceText.needsAction(tts)) {
                        Spacer(Modifier.size(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            TtsGuidanceButtons(tts, actions, tonal = true)
                        }
                    }
                } else {
                    Text(s.detail ?: setupDescription(s.item))
                    if (s.status != SetupStatus.OK) {
                        Spacer(Modifier.size(8.dp))
                        FtTonalButton(onClick = { actions.onFix(s.item) }) { Text(setupFixLabel(s.item)) }
                    }
                }
            }
        },
        trailingContent = {
            Icon(statusIcon, contentDescription = statusText, tint = tint)
        },
    ) { Text(setupTitle(s.item)) }
}

private fun setupIcon(item: SetupItem): ImageVector = when (item) {
    SetupItem.BLUETOOTH -> Icons.Rounded.Bluetooth
    SetupItem.NOTIFICATIONS -> Icons.Rounded.Notifications
    SetupItem.LOCATION -> Icons.Rounded.LocationOn
    SetupItem.BATTERY_OPTIMISATION -> Icons.Rounded.BatterySaver
    SetupItem.LIVE_UPDATES -> Icons.Rounded.NotificationsActive
    SetupItem.WATCH_FULL_SCREEN_ALARMS -> Icons.Rounded.WarningAmber
    SetupItem.WATCH_APP -> Icons.Rounded.Watch
    SetupItem.TTS_LANGUAGE -> Icons.Rounded.RecordVoiceOver
}

@Composable
internal fun setupTitle(item: SetupItem): String = stringResource(
    when (item) {
        SetupItem.BLUETOOTH -> R.string.setup_bluetooth
        SetupItem.NOTIFICATIONS -> R.string.setup_notifications
        SetupItem.LOCATION -> R.string.setup_location
        SetupItem.BATTERY_OPTIMISATION -> R.string.setup_battery
        SetupItem.LIVE_UPDATES -> R.string.setup_live_updates
        SetupItem.WATCH_FULL_SCREEN_ALARMS -> R.string.setup_watch_full_screen
        SetupItem.WATCH_APP -> R.string.setup_watch_app
        SetupItem.TTS_LANGUAGE -> R.string.setup_tts
    },
)

@Composable
private fun setupDescription(item: SetupItem): String = stringResource(
    when (item) {
        SetupItem.BLUETOOTH -> R.string.setup_bluetooth_desc
        SetupItem.NOTIFICATIONS -> R.string.setup_notifications_desc
        SetupItem.LOCATION -> R.string.setup_location_desc
        SetupItem.BATTERY_OPTIMISATION -> R.string.setup_battery_desc
        SetupItem.LIVE_UPDATES -> R.string.setup_live_updates_desc
        SetupItem.WATCH_FULL_SCREEN_ALARMS -> R.string.setup_watch_full_screen_desc
        SetupItem.WATCH_APP -> R.string.setup_watch_app_desc
        SetupItem.TTS_LANGUAGE -> R.string.setup_tts_desc
    },
)

@Composable
private fun setupFixLabel(item: SetupItem): String = stringResource(
    when (item) {
        SetupItem.BLUETOOTH, SetupItem.NOTIFICATIONS, SetupItem.LOCATION, SetupItem.BATTERY_OPTIMISATION -> R.string.setup_fix_allow
        SetupItem.LIVE_UPDATES -> R.string.setup_fix_open_settings
        SetupItem.WATCH_FULL_SCREEN_ALARMS -> R.string.setup_fix_show_how
        SetupItem.WATCH_APP -> R.string.setup_fix_watch
        SetupItem.TTS_LANGUAGE -> R.string.setup_fix_tts
    },
)

// ---------------------------------------------------------------------------------------------
// Safety
// ---------------------------------------------------------------------------------------------

/**
 * One-time safety note (PLAN §13). Also reachable from About. [onAccept] = null shows it
 * read-only (no button).
 */
@Composable
fun SafetyScreen(
    onAccept: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    SettingsScaffold(
        title = stringResource(R.string.safety_title),
        onBack = onBack,
        modifier = modifier,
        bottomBar = {
            if (onAccept != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    FtPrimaryButton(
                        onClick = onAccept,
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(16.dp),
                    ) { Text(stringResource(R.string.safety_accept)) }
                }
            }
        },
    ) {
        block("intro", topPadding = false) {
            Text(
                stringResource(R.string.safety_intro),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        group("points") {
            safetyPoints.forEach { (icon, title, body) ->
                row {
                    SegmentedListItem(
                        shapes = it,
                        leadingContent = {
                            FtShapeIcon(icon, MaterialShapes.Cookie6Sided.toShape(), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                        },
                        verticalAlignment = Alignment.Top,
                        supportingContent = { Text(stringResource(body)) },
                    ) { Text(stringResource(title), style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

private val safetyPoints: List<Triple<ImageVector, Int, Int>> = listOf(
    Triple(Icons.Rounded.Gavel, R.string.safety_not_dosimeter, R.string.safety_not_dosimeter_body),
    Triple(Icons.Rounded.Tune, R.string.safety_thresholds, R.string.safety_thresholds_body),
    Triple(Icons.Rounded.Warning, R.string.safety_can_fail, R.string.safety_can_fail_body),
    Triple(Icons.Rounded.Masks, R.string.safety_minerals, R.string.safety_minerals_body),
    Triple(Icons.Rounded.Forest, R.string.safety_places, R.string.safety_places_body),
)

// ---------------------------------------------------------------------------------------------
// Onboarding flow
// ---------------------------------------------------------------------------------------------

enum class OnboardingStep { WELCOME, SAFETY, SETUP }

/**
 * First-run flow: welcome → safety (must be accepted) → setup checklist. The step survives
 * configuration changes. Calls [PermissionsActions.onSafetyAccepted] when the safety note is
 * accepted and [PermissionsActions.onFinished] at the end.
 */
@Composable
fun OnboardingFlow(
    permissions: PermissionsUiState,
    actions: PermissionsActions,
    modifier: Modifier = Modifier,
    initialStep: OnboardingStep = OnboardingStep.WELCOME,
    safetyAlreadyAccepted: Boolean = false,
) {
    var step by rememberSaveable { mutableStateOf(initialStep) }
    // System back goes one step back inside the flow instead of leaving onboarding.
    androidx.activity.compose.BackHandler(enabled = step != OnboardingStep.WELCOME) {
        step = when (step) {
            OnboardingStep.SETUP -> if (safetyAlreadyAccepted) OnboardingStep.WELCOME else OnboardingStep.SAFETY
            else -> OnboardingStep.WELCOME
        }
    }
    AnimatedContent(
        targetState = step,
        transitionSpec = {
            val forward = targetState.ordinal > initialState.ordinal
            (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn()) togetherWith
                (slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
        },
        modifier = modifier,
        label = "onboarding",
    ) { s ->
        when (s) {
            OnboardingStep.WELCOME -> WelcomeScreen(onNext = {
                step = if (safetyAlreadyAccepted) OnboardingStep.SETUP else OnboardingStep.SAFETY
            })
            OnboardingStep.SAFETY -> SafetyScreen(
                onAccept = { actions.onSafetyAccepted(); step = OnboardingStep.SETUP },
                onBack = { step = OnboardingStep.WELCOME },
            )
            OnboardingStep.SETUP -> PermissionsScreen(
                state = permissions,
                actions = object : PermissionsActions by actions {
                    override fun onBack() { step = if (safetyAlreadyAccepted) OnboardingStep.WELCOME else OnboardingStep.SAFETY }
                },
                showBack = true,
                onContinue = actions::onFinished,
            )
        }
    }
}

@Composable
fun WelcomeScreen(onNext: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainer, modifier = modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                // Edge-to-edge like the rest of the app: keep the hero clear of the status bar and
                // the display cutout above, the navigation bar below, then add the screen's margin.
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp)
                .padding(top = 48.dp, bottom = 24.dp),
        ) {
        // The action stays pinned at the bottom; only the introduction scrolls (large fonts, small screens).
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Surface(
                shape = MaterialShapes.Cookie12Sided.toShape(),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                modifier = Modifier.size(112.dp),
            ) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Sensors, contentDescription = null, modifier = Modifier.size(56.dp))
                }
            }
            Spacer(Modifier.size(32.dp))
            Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.welcome_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.size(28.dp))
            WelcomePoint(Icons.AutoMirrored.Rounded.VolumeUp, MaterialShapes.Clover4Leaf, stringResource(R.string.welcome_point_ears))
            WelcomePoint(Icons.Rounded.Watch, MaterialShapes.Cookie6Sided, stringResource(R.string.welcome_point_watch))
            WelcomePoint(Icons.Rounded.Map, MaterialShapes.Pentagon, stringResource(R.string.welcome_point_finds))
            Spacer(Modifier.size(12.dp))
            Text(ftCpsCompareNote(), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.size(16.dp))
        }
            Spacer(Modifier.size(16.dp))
            FtPrimaryButton(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.welcome_start))
            }
        }
    }
}

@Composable
private fun WelcomePoint(icon: ImageVector, polygon: androidx.graphics.shapes.RoundedPolygon, text: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        FtShapeIcon(icon, polygon.toShape(), cs.secondaryContainer, cs.onSecondaryContainer)
        Spacer(Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
