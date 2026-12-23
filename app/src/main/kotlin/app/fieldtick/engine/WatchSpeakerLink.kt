package app.fieldtick.engine

import app.fieldtick.audio.OutputRoute
import app.fieldtick.model.AppSettings
import app.fieldtick.wearbridge.WatchSettingsMessage

/*
 * Phone side of the optional watch speaker (PLAN §7). Pure helpers used by [SurveyEngine]:
 * - the settings the watch needs ([watchSettingsMessage], sent at survey start and on change);
 * - whether the phone's own audio is on a headset ([isHeadsetRoute], carried in every LiveFrame so the watch keeps
 *   to alarms only while the user hears the phone in earbuds).
 */

/** The watch-speaker settings message for [s]. Equal settings give equal messages (used to detect changes). */
internal fun watchSettingsMessage(s: AppSettings) = WatchSettingsMessage(
    speaker = s.watch.speaker,
    speakerChangedAtMs = s.watch.speakerChangedAtMs,
    announceIntervalS = s.audio.announceIntervalS.takeIf { s.audio.announceEnabled } ?: 0,
    announceMinChangePct = s.audio.announceMinChangePct,
    announceItems = s.audio.announceItems,
    unit = s.display.doseRateUnit,
)

/** True for routes the user wears ([AudioStatus.outputRoute] holds an [OutputRoute] name). */
internal fun isHeadsetRoute(route: String): Boolean = when (runCatching { OutputRoute.valueOf(route) }.getOrNull()) {
    OutputRoute.BLUETOOTH, OutputRoute.BLE_AUDIO, OutputRoute.WIRED, OutputRoute.USB, OutputRoute.HEARING_AID -> true
    else -> false
}
