package app.fieldtick.settings.ui

import android.content.res.Resources
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.fieldtick.settings.R
import app.fieldtick.settings.TtsGuidanceActions
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.TtsStore
import app.fieldtick.settings.TtsVoiceLanguage
import app.fieldtick.settings.components.NoticeButton
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind

/**
 * Texts of [TtsGuidanceUi], shared by Settings › Sound and the setup checklist so both say the same.
 * Language names come as whole localised phrases ("pro češtinu", "po slovensky"), never inflected by code.
 */
object TtsGuidanceText {
    fun title(g: TtsGuidanceUi, res: Resources): String? = language(g)?.let { res.getString(R.string.tts_guide_title, obj(it, res)) }

    /** Explanation (no trailing call to action, see [callToAction]). */
    fun body(g: TtsGuidanceUi, res: Resources): String {
        val fallback = language(g)?.takeIf { it != TtsVoiceLanguage.EN }?.let { res.getString(R.string.tts_guide_fallback) }
        val main = when (g) {
            TtsGuidanceUi.Checking -> res.getString(R.string.tts_guide_checking)
            is TtsGuidanceUi.Ready -> res.getString(R.string.tts_guide_ready, adv(g.language, res), g.engineLabel)
            is TtsGuidanceUi.Download -> res.getString(R.string.tts_guide_download, obj(g.language, res), g.engineLabel)
            is TtsGuidanceUi.SwitchEngine -> when {
                !g.candidateReady -> res.getString(R.string.tts_guide_switch_download, obj(g.language, res), g.candidate.label)
                g.currentLabel != null ->
                    res.getString(R.string.tts_guide_switch_ready, obj(g.language, res), g.candidate.label, g.currentLabel)
                else -> res.getString(R.string.tts_guide_switch_ready_short, obj(g.language, res), g.candidate.label)
            }
            is TtsGuidanceUi.InstallEngine ->
                if (g.installed.isEmpty()) {
                    res.getString(R.string.tts_guide_install_nothing)
                } else {
                    res.getString(R.string.tts_guide_install, obj(g.language, res)) + " " +
                        res.getString(R.string.tts_guide_installed_list, g.installed.joinToString(", "))
                }
            is TtsGuidanceUi.Unknown -> res.getString(R.string.tts_guide_unknown)
        }
        val needsAction = g !is TtsGuidanceUi.Ready && g !is TtsGuidanceUi.Checking && g !is TtsGuidanceUi.Unknown
        return if (needsAction && fallback != null) "$main $fallback" else main
    }

    /** The line right above the buttons, if any. */
    fun callToAction(g: TtsGuidanceUi, res: Resources): String? = when (g) {
        is TtsGuidanceUi.InstallEngine ->
            res.getString(if (g.options.isEmpty()) R.string.tts_guide_install_nostore else R.string.tts_guide_install_pick)
        else -> null
    }

    /** Body and call to action in one text. */
    fun full(g: TtsGuidanceUi, res: Resources): String = listOfNotNull(body(g, res), callToAction(g, res)).joinToString("\n")

    fun language(g: TtsGuidanceUi): TtsVoiceLanguage? = when (g) {
        TtsGuidanceUi.Checking -> null
        is TtsGuidanceUi.Ready -> g.language
        is TtsGuidanceUi.Download -> g.language
        is TtsGuidanceUi.SwitchEngine -> g.language
        is TtsGuidanceUi.InstallEngine -> g.language
        is TtsGuidanceUi.Unknown -> g.language
    }

    /** True when the user should do something (show the card / count the checklist row). */
    fun needsAction(g: TtsGuidanceUi): Boolean = g !is TtsGuidanceUi.Ready && g !is TtsGuidanceUi.Checking

    private fun obj(l: TtsVoiceLanguage, res: Resources) = res.getString(
        when (l) {
            TtsVoiceLanguage.EN -> R.string.tts_lang_obj_en
            TtsVoiceLanguage.CS -> R.string.tts_lang_obj_cs
            TtsVoiceLanguage.SK -> R.string.tts_lang_obj_sk
        },
    )

    private fun adv(l: TtsVoiceLanguage, res: Resources) = res.getString(
        when (l) {
            TtsVoiceLanguage.EN -> R.string.tts_lang_adv_en
            TtsVoiceLanguage.CS -> R.string.tts_lang_adv_cs
            TtsVoiceLanguage.SK -> R.string.tts_lang_adv_sk
        },
    )
}

/** Resources that follow the composition's configuration (locale). */
@Composable
internal fun guidanceResources(): Resources {
    LocalConfiguration.current
    return LocalContext.current.resources
}

/** Settings › Sound card for anything but [TtsGuidanceUi.Ready] / [TtsGuidanceUi.Checking]. */
@Composable
internal fun TtsGuidanceCard(g: TtsGuidanceUi, actions: TtsGuidanceActions) {
    val res = guidanceResources()
    NoticeCard(
        kind = NoticeKind.INFO,
        title = TtsGuidanceText.title(g, res) ?: stringResource(R.string.tts_header),
        body = TtsGuidanceText.full(g, res),
        icon = Icons.Outlined.RecordVoiceOver,
        actions = { TtsGuidanceButtons(g, actions, tonal = false) },
    )
}

/** The buttons for [g]: download, switch engine, install an engine, or check again. */
@Composable
fun TtsGuidanceButtons(g: TtsGuidanceUi, actions: TtsGuidanceActions, tonal: Boolean) {
    @Composable
    fun button(label: String, onClick: () -> Unit) {
        if (tonal) FilledTonalButton(onClick = onClick) { Text(label) } else NoticeButton(onClick = onClick) { Text(label) }
    }
    when (g) {
        TtsGuidanceUi.Checking, is TtsGuidanceUi.Ready -> Unit
        is TtsGuidanceUi.Download -> button(stringResource(R.string.tts_guide_download_button)) { actions.onInstallTtsVoice(g.language.tag) }
        is TtsGuidanceUi.SwitchEngine -> {
            button(stringResource(R.string.tts_guide_use, g.candidate.label)) { actions.onSelectTtsEngine(g.candidate.packageName) }
            if (g.currentCanDownload && g.currentLabel != null) {
                button(stringResource(R.string.tts_guide_download_in, g.currentLabel)) { actions.onInstallTtsVoice(g.language.tag) }
            }
        }
        is TtsGuidanceUi.InstallEngine ->
            if (g.options.isEmpty()) {
                button(stringResource(R.string.tts_system_settings)) { actions.onOpenSystemTtsSettings() }
            } else {
                g.options.forEach { o -> button(installOptionLabel(o)) { actions.onInstallTtsEngine(o) } }
            }
        is TtsGuidanceUi.Unknown -> {
            button(stringResource(R.string.tts_guide_recheck)) { actions.onRecheckTts() }
            button(stringResource(R.string.tts_system_settings)) { actions.onOpenSystemTtsSettings() }
        }
    }
}

@Composable
private fun installOptionLabel(o: TtsInstallOptionUi): String = stringResource(
    R.string.tts_guide_option, o.name,
    stringResource(if (o.store == TtsStore.PLAY) R.string.tts_store_play else R.string.tts_store_fdroid),
)
