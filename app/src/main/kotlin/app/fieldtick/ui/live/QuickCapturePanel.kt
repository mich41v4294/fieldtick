package app.fieldtick.ui.live

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import app.fieldtick.R
import app.fieldtick.model.FindVisibility
import app.fieldtick.designsystem.FtElevation
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.ftMinTouchTarget
import app.fieldtick.designsystem.ftSunlightBorder
import app.fieldtick.designsystem.levelColor
import app.fieldtick.live.LiveFormat
import app.fieldtick.live.LiveSnackbarBottomOffset
import app.fieldtick.live.LiveUiState
import app.fieldtick.live.liveSnackbarInset
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.sessions.model.VoiceUiState
import app.fieldtick.sessions.ui.VoiceNoteActions
import app.fieldtick.sessions.ui.VoiceRecorderPanel
import app.fieldtick.sessions.ui.common.visibilityLabel
import app.fieldtick.ui.adaptive.LocalAdaptiveInfo
import app.fieldtick.ui.adaptive.WidthClass
import app.fieldtick.live.R as LiveR
import app.fieldtick.sessions.R as SessionsR

/** Test tag of the panel card. */
internal const val QUICK_CAPTURE_TAG = "quick-capture-panel"

/** What the panel header says about the detector now: the live dose rate and its level (text as well as colour). */
@Stable
data class QuickCaptureLive(
    /** Formatted live dose rate with unit, null when there is no reading. */
    val rate: String?,
    val level: AlarmLevel,
    /** The captured dose rate is shown in this unit. */
    val unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
)

/** The live header values from the Live screen's state. */
internal fun quickCaptureLive(state: LiveUiState): QuickCaptureLive = QuickCaptureLive(
    rate = state.reading?.takeIf { state.level != AlarmLevel.CONNECTION_LOST }
        ?.let { LiveFormat.doseRateText(it.doseRateMicroSvH, state.display.doseRateUnit) },
    level = state.level,
    unit = state.display.doseRateUnit,
)

/** What the panel's buttons do; every edit saves at once, there is no Save. */
@Stable
interface QuickCaptureActions {
    fun onNameChange(text: String) {}
    fun onTakePhoto() {}
    fun onPickPhoto() {}
    fun onSetVisibility(visibility: FindVisibility) {}
    fun onUndo() {}
    fun onOpenDetails() {}
    fun onDone() {}
}

/**
 * The quick-capture card shown after Mark find: a docked, non-modal card (the Live toolbar stays reachable under it).
 * Header (live dose rate and level, the find's captured dose) and the Undo / Open details / Done row are pinned; the
 * name, photo, voice and visibility controls scroll between them when the text is large or the window short.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickCapturePanel(
    ui: QuickCaptureUi,
    live: QuickCaptureLive,
    defaultName: String,
    actions: QuickCaptureActions,
    voice: VoiceUiState,
    voiceActions: VoiceNoteActions,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val announce = stringResource(R.string.ft_qc_announce)
    // Said when the panel opens and again when it switches to the next find.
    LaunchedEffect(ui.find.id) { view.announceForAccessibility(announce) }
    val min = ftMinTouchTarget()
    Surface(
        modifier.semantics { isTraversalGroup = true }.testTag(QUICK_CAPTURE_TAG),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = FtElevation.raised,
        shadowElevation = FtElevation.floating,
        border = ftSunlightBorder(),
    ) {
        Column(Modifier.heightIn(max = maxHeight)) {
            Header(ui, live, actions)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NameField(ui.find, defaultName, actions)
                CaptureButtons(voice, voiceActions, actions)
                VisibilityChooser(ui.find.visibility, actions)
                CaptureCounts(ui)
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FtSecondaryButton(actions::onOpenDetails, Modifier.heightIn(min = min)) { Text(stringResource(R.string.ft_qc_open_details)) }
                FtPrimaryButton(actions::onDone, Modifier.heightIn(min = min)) { Text(stringResource(R.string.ft_voice_sheet_done)) }
            }
        }
    }
}

@Composable
private fun Header(ui: QuickCaptureUi, live: QuickCaptureLive, actions: QuickCaptureActions) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ft_qc_title),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            // Undo is a small pill beside the title for the ten seconds it is on offer.
            if (ui.undoAvailable) {
                FtSecondaryButton(actions::onUndo, Modifier.heightIn(min = ftMinTouchTarget()), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 16.dp)) {
                    Icon(Icons.Rounded.Undo, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.ft_action_undo))
                }
            }
        }
        // One line: the dose captured with the find, then the live dose rate and its level (words, plus a dot as a cue).
        // No line break inside a unit ("µSv/" + "h"): a word joiner after the slash.
        val captured = LiveFormat.doseRateText(ui.find.peakDoseRate, live.unit).replace("/", "/\u2060")
        val summary = live.rate?.replace("/", "/\u2060")?.let { stringResource(R.string.ft_qc_summary, captured, it, levelLabel(live.level)) }
            ?: stringResource(R.string.ft_qc_summary_nodata, captured)
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Box(Modifier.padding(top = 6.dp).size(10.dp).background(levelColor(live.level), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(summary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun levelLabel(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> LiveR.string.live_level_none
        AlarmLevel.NOTICE -> LiveR.string.live_level_notice
        AlarmLevel.WARNING -> LiveR.string.live_level_warning
        AlarmLevel.DANGER -> LiveR.string.live_level_danger
        AlarmLevel.CONNECTION_LOST -> LiveR.string.live_level_lost
    },
)

/**
 * The name, showing the default ("Find 27 Dec") until the user types: the default is never stored (a stored name changes
 * how Records shows the find), and clearing the field gives the default back. The IME opens only when the user taps it.
 */
@Composable
private fun NameField(find: QuickFind, defaultName: String, actions: QuickCaptureActions) {
    val initial = find.name.ifBlank { defaultName }
    var value by rememberSaveable(find.id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial)) }
    var untouched by rememberSaveable(find.id) { mutableStateOf(true) }
    val focus = LocalFocusManager.current
    FtTextField(
        value = value,
        onValueChange = {
            untouched = false
            value = it
            actions.onNameChange(if (it.text == defaultName) "" else it.text)
        },
        label = { Text(stringResource(SessionsR.string.st_name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ftMinTouchTarget())
            // A tap into the untouched default selects it, so typing replaces it.
            .onFocusChanged { f -> if (f.isFocused && untouched && value.text == defaultName) value = value.copy(selection = TextRange(0, value.text.length)) },
    )
}

@Composable
private fun CaptureButtons(voice: VoiceUiState, voiceActions: VoiceNoteActions, actions: QuickCaptureActions) {
    val min = ftMinTouchTarget()
    val voiceBusy = voice.recorder !is VoiceRecorderUi.Idle
    // At large text the labels do not fit one row: the pills become icon-only (their descriptions are the full names).
    val iconOnly = LocalDensity.current.fontScale > 1.5f
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // While recording or saving the full recorder (timer, level, stop) comes first, so Stop is never scrolled away.
        if (voiceBusy) VoiceRecorderPanel(voice, voiceActions)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapturePill(Icons.Rounded.AddAPhoto, stringResource(R.string.ft_qc_photo), stringResource(SessionsR.string.st_take_photo), iconOnly, min, actions::onTakePhoto, Modifier.weight(1f))
            // The gallery is the second way to the same photo: always icon-only (its description is "From gallery"), which
            // leaves the room for the Photo and Voice labels in Czech and Slovak too.
            CapturePill(Icons.Rounded.PhotoLibrary, "", stringResource(SessionsR.string.st_pick_photo), true, min, actions::onPickPhoto, Modifier.width(64.dp))
            if (!voiceBusy) {
                CapturePill(Icons.Rounded.Mic, stringResource(R.string.ft_qc_voice), stringResource(R.string.ft_action_voice_note), iconOnly, min, voiceActions::onVoiceRecordStart, Modifier.weight(1f))
            }
        }
    }
}

/** A tonal pill: icon and short label, or the icon alone (with the full name as its description). */
@Composable
private fun CapturePill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    description: String,
    iconOnly: Boolean,
    min: Dp,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    FtTonalButton(
        onClick,
        modifier.heightIn(min = min).semantics { contentDescription = description },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (iconOnly) 0.dp else 8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp))
        if (!iconOnly) {
            Spacer(Modifier.width(4.dp))
            Text(label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** What was already added to the find (photos, voice notes), under the controls so the controls stay in view. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptureCounts(ui: QuickCaptureUi) {
    if (ui.find.photos == 0 && ui.voiceNotes == 0) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (ui.find.photos > 0) {
            Text(
                pluralStringResource(R.plurals.ft_qc_photos, ui.find.photos, ui.find.photos),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (ui.voiceNotes > 0) {
            Text(
                stringResource(R.string.ft_voice_sheet_saved, ui.voiceNotes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Private / Group / Shareable as chips that wrap (a three-segment row clipped "Shareable" and "Zdieľateľné" on narrow phones). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisibilityChooser(current: FindVisibility, actions: QuickCaptureActions) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(SessionsR.string.st_vis_title), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (v in FindVisibility.entries) {
                val selected = v == current
                FtFilterChip(
                    selected = selected,
                    onClick = { actions.onSetVisibility(v) },
                    label = { Text(visibilityLabel(v), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                    leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }) else null,
                    modifier = Modifier.heightIn(min = ftMinTouchTarget()),
                )
            }
        }
    }
}

/**
 * Where the panel docks: just above the floating toolbar (the same place the snackbars use), full width on a phone and as
 * a fixed-width side card on medium and wider windows; on a short landscape window the card keeps clear of the toolbar on
 * the end edge. [snackbars] sit above the panel. Report sizes: [onPanelHeight] is the panel alone (Live shrinks the hero to
 * stay above it), [onStackHeight] panel plus snackbars (the content scrolls clear of it).
 */
@Composable
internal fun BoxScope.QuickCaptureDock(
    ui: QuickCaptureUi?,
    toolbarHeight: Dp,
    reduceMotion: Boolean,
    onPanelHeight: (Int) -> Unit,
    onStackHeight: (Int) -> Unit,
    snackbars: @Composable () -> Unit,
    panel: @Composable (ui: QuickCaptureUi, maxHeight: Dp, Modifier) -> Unit,
) {
    val info = LocalAdaptiveInfo.current
    BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val sideCard = info.width >= WidthClass.MEDIUM
        val shortLandscape = sideCard && maxHeight < 520.dp && maxWidth >= maxHeight * 0.9f
        val bottom = when {
            shortLandscape -> liveSnackbarInset(0.dp)
            toolbarHeight.isSpecified -> liveSnackbarInset(toolbarHeight)
            else -> LiveSnackbarBottomOffset
        }
        val fontScale = LocalDensity.current.fontScale
        val room = (maxHeight - bottom).coerceAtLeast(160.dp)
        val panelMax = when {
            shortLandscape -> room * 0.92f
            sideCard -> room * 0.92f
            fontScale > 1.5f -> room * 0.54f
            fontScale > 1.15f -> room * 0.6f
            else -> room * 0.58f
        }.coerceAtLeast(200.dp)
        val sideWidth = if (fontScale > 1.3f) 460.dp else 400.dp
        Column(
            Modifier
                .align(if (sideCard) Alignment.BottomEnd else Alignment.BottomCenter)
                .padding(bottom = bottom)
                .padding(end = if (shortLandscape) 96.dp else 0.dp)
                .then(if (sideCard) Modifier.widthIn(max = sideWidth).padding(horizontal = 16.dp) else Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                .onSizeChanged { onStackHeight(it.height) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            snackbars()
            // The last panel stays composed while it slides away.
            var last by remember { mutableStateOf<QuickCaptureUi?>(null) }
            if (ui != null) last = ui
            LaunchedEffect(ui) { if (ui == null) onPanelHeight(0) }
            AnimatedVisibility(
                visible = ui != null,
                enter = if (reduceMotion) EnterTransition.None else slideInVertically { it / 2 } + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else slideOutVertically { it / 2 } + fadeOut(),
            ) {
                last?.let { shown ->
                    Box(Modifier.padding(top = 8.dp)) { panel(shown, panelMax, Modifier.fillMaxWidth().onSizeChanged { s -> onPanelHeight(s.height) }) }
                }
            }
        }
    }
}
