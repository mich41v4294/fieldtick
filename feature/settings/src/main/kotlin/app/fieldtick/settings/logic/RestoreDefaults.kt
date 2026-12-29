package app.fieldtick.settings.logic

import androidx.annotation.StringRes
import app.fieldtick.model.AppSettings
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsDestination

/**
 * "Restore defaults" of one settings page: which pages have it and which stored values belong to a page.
 * Only the keys the page shows are touched (the defaults come from the data classes that `SettingsRegistry` proves
 * against), so everything else stays: the observer name (an identity), the dose log, the internal watch-speaker clock,
 * and every setting that lives on another page. Group identity, backups, calibrations and credentials are not settings
 * of these pages at all.
 */
object RestoreDefaults {
    /** The pages with a "Restore defaults" menu item, in the order of the Settings root. */
    val pages: List<SettingsDestination> = listOf(
        SettingsDestination.ALARMS, SettingsDestination.SOUND, SettingsDestination.DISPLAY, SettingsDestination.WATCH,
        SettingsDestination.MAP, SettingsDestination.SHARING, SettingsDestination.PRIVACY,
    )

    fun supports(page: SettingsDestination): Boolean = page in pages

    /** The page title as the dialog names it. */
    @StringRes
    fun titleRes(page: SettingsDestination): Int = when (page) {
        SettingsDestination.ALARMS -> R.string.alarms_title
        SettingsDestination.SOUND -> R.string.sound_title
        SettingsDestination.DISPLAY -> R.string.display_title
        SettingsDestination.WATCH -> R.string.watch_title
        SettingsDestination.MAP -> R.string.map_title
        SettingsDestination.SHARING -> R.string.sharing_title
        SettingsDestination.PRIVACY -> R.string.privacy_title
        else -> error("no restore-defaults page: $page")
    }

    /** [current] with the stored settings of [page] back at their defaults. */
    fun restore(page: SettingsDestination, current: AppSettings, nowMs: Long): AppSettings =
        copyPage(page, from = AppSettings(), into = current, nowMs = nowMs)

    /**
     * [into] with the stored settings of [page] taken from [from]. Restore uses the defaults as [from]; Undo uses the
     * settings from before the restore, applied to whatever the settings are by then, so an edit made on another page
     * in the meantime is not overwritten.
     *
     * Privacy keeps its values in the UI preferences (not in [AppSettings]) and is handled by the caller.
     */
    fun copyPage(page: SettingsDestination, from: AppSettings, into: AppSettings, nowMs: Long): AppSettings = when (page) {
        SettingsDestination.ALARMS -> into.copy(alarm = from.alarm)
        // The value-display choice sits on the Detector screen, not on this page: it stays.
        SettingsDestination.DISPLAY -> into.copy(display = from.display.copy(valueDisplay = into.display.valueDisplay))
        SettingsDestination.MAP -> into.copy(map = from.map)
        SettingsDestination.SOUND -> into.copy(
            audio = from.audio,
            // The watch speaker is on the Sound page. A change stamps the time so the newer side wins when the watch syncs.
            watch = into.watch.copy(
                speaker = from.watch.speaker,
                speakerChangedAtMs = if (from.watch.speaker != into.watch.speaker) nowMs else into.watch.speakerChangedAtMs,
            ),
        )
        SettingsDestination.WATCH -> into.copy(
            watch = into.watch.copy(hapticGeiger = from.watch.hapticGeiger, relayHz = from.watch.relayHz),
        )
        SettingsDestination.SHARING -> into.copy(
            // The observer name is who the user is, not a preference.
            sharing = into.sharing.copy(
                privateByDefault = from.sharing.privateByDefault,
                sharePrivateFindsViaMqtt = from.sharing.sharePrivateFindsViaMqtt,
                blurMeters = from.sharing.blurMeters,
                trimStartEndMeters = from.sharing.trimStartEndMeters,
                trimStartEndMinutes = from.sharing.trimStartEndMinutes,
            ),
        )
        else -> into
    }
}
