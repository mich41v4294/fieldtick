@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Earbuds
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtRadioButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.AuditionKind
import app.fieldtick.settings.AuditionPhase
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.SoundModeOrder
import app.fieldtick.settings.TtsLanguageOption
import app.fieldtick.settings.components.ChoiceDialog
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeButton
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SliderRow
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt
import java.util.Locale
import kotlin.math.roundToInt

/** Announcement interval choices, seconds. */
internal val AnnounceIntervals = listOf(30, 60, 120, 300)

private enum class SoundDialog { ENGINE, LANGUAGE }

@Composable
fun SoundSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    val au = settings.audio
    val tts = state.tts
    val locale = currentLocale()
    val set: (AudioConfig) -> Unit = { actions.onSettingsChange(settings.copy(audio = it)) }
    var dialog by rememberSaveable { mutableStateOf<SoundDialog?>(null) }
    var editingProfile by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsScaffold(
        title = stringResource(R.string.sound_title), onBack = actions::onBack, modifier = modifier,
        actions = { RestoreDefaultsMenu(SettingsDestination.SOUND, actions) },
    ) {
        if (state.surveyRunning) {
            block("survey_running", topPadding = false) {
                NoticeCard(
                    kind = NoticeKind.INFO,
                    title = stringResource(R.string.sound_survey_running_title),
                    body = stringResource(R.string.sound_survey_running_body),
                    actions = {
                        NoticeButton(onClick = actions::onStopSurvey) {
                            Text(stringResource(R.string.sound_stop_survey))
                        }
                    },
                )
            }
        }
        group("profiles", header = { stringResource(R.string.sound_profiles_header) }, footer = { stringResource(R.string.sound_profiles_footer) }) {
            soundProfileRows(au, set, onEdit = { editingProfile = it })
        }

        group("mode", header = { stringResource(R.string.sound_mode_header) }, footer = { stringResource(R.string.sound_mode_footer) }) {
            SoundModeOrder.forEach { mode ->
                // What this row's button shows: play (idle), pause (its sample playing) or resume (paused).
                val audition = state.audition?.takeIf { it.kind == AuditionKind.SOUND_MODE && it.mode == mode }
                row { shapes ->
                    SegmentedListItem(
                        selected = au.soundMode == mode,
                        onClick = { set(au.copy(soundMode = mode)) },
                        shapes = shapes,
                        leadingContent = { FtRadioButton(selected = au.soundMode == mode, onClick = null) },
                        trailingContent = if (mode != SoundMode.OFF) {
                            {
                                AuditionButton(
                                    phase = audition?.phase,
                                    modeName = soundModeName(mode),
                                    onPlay = { actions.onAuditionSound(mode) },
                                    onPause = actions::onPauseAudition,
                                    onResume = actions::onResumeAudition,
                                )
                            }
                        } else null,
                        supportingContent = { Text(soundModeDescription(mode)) },
                    ) { Text(soundModeName(mode)) }
                }
            }
        }

        group("volume") {
            row {
                SliderRow(
                    it, stringResource(R.string.sound_volume),
                    value = au.volume * 100f, valueRange = 0f..100f, steps = 19,
                    onValueChangeFinished = { v -> set(au.copy(volume = (v / 100f).coerceIn(0f, 1f))) },
                    valueLabel = { v -> Fmt.percent(v.roundToInt()) },
                    leading = { FtRowIcon(Icons.AutoMirrored.Rounded.VolumeUp) },
                    summary = stringResource(R.string.sound_volume_summary),
                )
            }
        }

        group("announce", header = { stringResource(R.string.sound_announce_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.sound_announce_enabled), au.announceEnabled, { v -> set(au.copy(announceEnabled = v)) },
                    summary = stringResource(R.string.sound_announce_enabled_summary),
                    leading = { FtRowIcon(Icons.Rounded.Campaign) },
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.sound_announce_interval),
                    options = AnnounceIntervals,
                    selected = AnnounceIntervals.minBy { s -> kotlin.math.abs(s - au.announceIntervalS) },
                    onSelect = { s -> set(au.copy(announceIntervalS = s)) },
                    label = { s -> intervalLabel(s) },
                    enabled = au.announceEnabled,
                )
            }
            row {
                val always = stringResource(R.string.sound_announce_always)
                SliderRow(
                    it, stringResource(R.string.sound_announce_min_change),
                    value = au.announceMinChangePct.toFloat(), valueRange = 0f..100f, steps = 19,
                    onValueChangeFinished = { v -> set(au.copy(announceMinChangePct = v.roundToInt())) },
                    valueLabel = { v -> if (v.roundToInt() == 0) always else "> " + Fmt.percent(v.roundToInt()) },
                    summary = stringResource(R.string.sound_announce_min_change_summary),
                    enabled = au.announceEnabled,
                )
            }
            row {
                ContentRow(it, supporting = {
                    Column {
                        Text(stringResource(R.string.sound_announce_items_summary))
                        Spacer(Modifier.size(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AnnounceItem.entries.forEach { item ->
                                val on = item in au.announceItems
                                FtFilterChip(
                                    selected = on,
                                    enabled = au.announceEnabled,
                                    onClick = {
                                        val next = if (on) au.announceItems - item else au.announceItems + item
                                        if (next.isNotEmpty()) set(au.copy(announceItems = next))
                                    },
                                    label = { Text(announceItemName(item)) },
                                    leadingIcon = if (on) {
                                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                                    } else null,
                                )
                            }
                        }
                    }
                }) { Text(stringResource(R.string.sound_announce_items)) }
            }
        }

        group("handsfree", header = { stringResource(R.string.sound_handsfree_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.sound_headset_button), au.headsetButtonAnnounces, { v -> set(au.copy(headsetButtonAnnounces = v)) },
                    summary = stringResource(R.string.sound_headset_button_summary),
                    leading = { FtRowIcon(Icons.Rounded.Earbuds) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.sound_phone_speaker), au.alarmsOnPhoneSpeaker, { v -> set(au.copy(alarmsOnPhoneSpeaker = v)) },
                    summary = stringResource(R.string.sound_phone_speaker_summary),
                    leading = { FtRowIcon(Icons.Rounded.PhoneAndroid) },
                )
            }
            row {
                WatchSpeakerRow(it, settings.watch.speaker) { v ->
                    actions.onSettingsChange(
                        settings.copy(watch = settings.watch.copy(speaker = v, speakerChangedAtMs = System.currentTimeMillis())),
                    )
                }
            }
        }

        if (tts.error != null) {
            block("tts_error") { NoticeCard(NoticeKind.ERROR, stringResource(R.string.tts_error_title), body = tts.error) }
        }

        group("voice", header = { stringResource(R.string.tts_header) }) {
            row {
                NavRow(
                    it, stringResource(R.string.tts_engine),
                    onClick = { dialog = SoundDialog.ENGINE },
                    summary = tts.engines.firstOrNull { e -> e.packageName == tts.selectedEngine }?.label
                        ?: stringResource(R.string.tts_engine_default),
                    leading = { FtRowIcon(Icons.Rounded.RecordVoiceOver) },
                    enabled = tts.engines.isNotEmpty(),
                )
            }
            row {
                val tag = au.ttsLanguageTag
                val selectedLang = tts.languages.firstOrNull { l -> l.tag == tag }
                NavRow(
                    it, stringResource(R.string.tts_language),
                    onClick = { dialog = SoundDialog.LANGUAGE },
                    summary = when {
                        tag == null -> stringResource(R.string.tts_language_default)
                        selectedLang != null && !selectedLang.available ->
                            stringResource(R.string.tts_language_unavailable_fallback, selectedLang.displayName, tts.effectiveLanguage ?: displayNameOf("en", locale))
                        selectedLang != null -> selectedLang.displayName
                        else -> displayNameOf(tag, locale)
                    },
                    leading = { FtRowIcon(Icons.Rounded.Language) },
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.tts_rate),
                    value = au.speechRate, valueRange = 0.5f..2f, steps = 14,
                    onValueChangeFinished = { v -> set(au.copy(speechRate = (v * 10f).roundToInt() / 10f)) },
                    valueLabel = { v -> Fmt.rate((v * 10f).roundToInt() / 10f, locale) },
                    leading = { FtRowIcon(Icons.Rounded.Speed) },
                )
            }
            row {
                ContentRow(it, supporting = {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FtPrimaryButton(onClick = actions::onTestVoice, enabled = tts.ready) {
                            Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.tts_test))
                        }
                        FtSecondaryButton(onClick = actions::onOpenSystemTtsSettings) {
                            Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.tts_system_settings))
                        }
                    }
                }) { Text(stringResource(R.string.tts_test_summary)) }
            }
        }

        // What to do so the wanted language is spoken, from what the installed engines report.
        if (TtsGuidanceText.needsAction(tts.guidance)) {
            block("tts_guidance") { TtsGuidanceCard(tts.guidance, actions) }
        }
    }

    editingProfile?.let { id ->
        SoundProfileDialog(
            au, id,
            onSave = { updated, move -> set(au.withEditedProfile(updated, move)) },
            onDismiss = { editingProfile = null },
        )
    }

    when (dialog) {
        SoundDialog.ENGINE -> ChoiceDialog(
            title = stringResource(R.string.tts_engine),
            options = listOf<String?>(null) + tts.engines.map { it.packageName },
            selected = tts.selectedEngine,
            label = { pkg -> if (pkg == null) stringResource(R.string.tts_engine_default) else tts.engines.first { it.packageName == pkg }.label },
            supporting = { pkg -> pkg },
            onSelect = actions::onSelectTtsEngine,
            onDismiss = { dialog = null },
        )
        SoundDialog.LANGUAGE -> {
            val options = listOf<TtsLanguageOption?>(null) + tts.languages
            ChoiceDialog(
                title = stringResource(R.string.tts_language),
                options = options,
                selected = options.firstOrNull { it?.tag == au.ttsLanguageTag },
                label = { opt -> opt?.displayName ?: stringResource(R.string.tts_language_default) },
                supporting = { opt ->
                    when {
                        opt == null -> null
                        opt.needsDownload -> stringResource(R.string.tts_language_needs_download)
                        !opt.available -> stringResource(R.string.tts_language_not_installed)
                        else -> null
                    }
                },
                onSelect = { opt ->
                    set(au.copy(ttsLanguageTag = opt?.tag))
                    if (opt != null && opt.needsDownload) actions.onInstallTtsVoice(opt.tag)
                },
                onDismiss = { dialog = null },
            )
        }
        null -> Unit
    }
}

internal fun displayNameOf(tag: String, locale: Locale): String =
    Locale.forLanguageTag(tag).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }

/**
 * The play/pause button of a sound-mode row. Idle it is outlined, so it never looks like the
 * selected row's tonal fill; while its sample plays (or waits paused) it is filled with a
 * pause/resume icon, making the running state obvious and pausable with the same button.
 *
 * @param phase null = nothing of this mode is playing.
 */
@Composable
internal fun AuditionButton(
    phase: AuditionPhase?,
    modeName: String,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
) {
    when (phase) {
        AuditionPhase.PLAYING -> FtIconButton(
            icon = Icons.Rounded.Pause,
            label = stringResource(R.string.sound_audition_pause, modeName),
            onClick = onPause,
            colors = IconButtonDefaults.filledIconButtonColors(),
        )
        AuditionPhase.PAUSED -> FtIconButton(
            icon = Icons.Rounded.PlayArrow,
            label = stringResource(R.string.sound_audition_resume, modeName),
            onClick = onResume,
            colors = IconButtonDefaults.filledIconButtonColors(),
        )
        null -> FtIconButton(
            icon = Icons.Rounded.PlayArrow,
            label = stringResource(R.string.sound_audition, modeName),
            onClick = onPlay,
            colors = IconButtonDefaults.outlinedIconButtonColors(),
        )
    }
}

@Composable
internal fun intervalLabel(seconds: Int): String =
    if (seconds < 60) stringResource(R.string.unit_seconds_short, seconds)
    else stringResource(R.string.unit_minutes_short, seconds / 60)

@Composable
internal fun soundModeName(mode: SoundMode): String = stringResource(
    when (mode) {
        SoundMode.OFF -> R.string.sound_mode_off
        SoundMode.GEIGER -> R.string.sound_mode_geiger
        SoundMode.VARIO -> R.string.sound_mode_vario
        SoundMode.ANOMALY_ONLY -> R.string.sound_mode_anomaly
        SoundMode.MIXED -> R.string.sound_mode_mixed
    },
)

@Composable
private fun soundModeDescription(mode: SoundMode): String = stringResource(
    when (mode) {
        SoundMode.OFF -> R.string.sound_mode_off_desc
        SoundMode.GEIGER -> R.string.sound_mode_geiger_desc
        SoundMode.VARIO -> R.string.sound_mode_vario_desc
        SoundMode.ANOMALY_ONLY -> R.string.sound_mode_anomaly_desc
        SoundMode.MIXED -> R.string.sound_mode_mixed_desc
    },
)

@Composable
internal fun announceItemName(item: AnnounceItem): String = stringResource(
    when (item) {
        AnnounceItem.DOSE_RATE -> R.string.announce_dose_rate
        AnnounceItem.CPS -> R.string.announce_cps
        AnnounceItem.BACKGROUND_RATIO -> R.string.announce_background_ratio
        AnnounceItem.TREND -> R.string.announce_trend
        AnnounceItem.SESSION_DOSE -> R.string.announce_session_dose
    },
)
