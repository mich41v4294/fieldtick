package app.fieldtick.ui.onboarding

import androidx.annotation.StringRes
import app.fieldtick.R
import app.fieldtick.settings.PermissionsUiState
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.SetupItemState
import app.fieldtick.settings.SetupStatus
import app.fieldtick.ui.connect.TextResolver

/** Result of probing the speech engine for Czech/Slovak voices. */
enum class TtsCheck { CHECKING, FAILED, NO_CZECH_OR_SLOVAK, OK }

/** Everything the setup checklist depends on, read from the system at one moment (see [AndroidSetupProbe]). */
data class SetupSnapshot(
    val sdkInt: Int,
    /** BLUETOOTH_SCAN and BLUETOOTH_CONNECT granted. */
    val bluetoothGranted: Boolean = false,
    val bluetoothOn: Boolean = false,
    /** POST_NOTIFICATIONS granted (always true below API 33). */
    val notificationPermission: Boolean = false,
    /** NotificationManager.areNotificationsEnabled(). */
    val notificationsEnabled: Boolean = false,
    /** The Alarms channel is not blocked. */
    val alarmChannelEnabled: Boolean = true,
    val fineLocation: Boolean = false,
    val coarseLocation: Boolean = false,
    /** Location services (GPS) are on. */
    val locationEnabled: Boolean = true,
    val ignoringBatteryOptimisations: Boolean = false,
    /** NotificationManager.canPostPromotedNotifications(); null below API 36. */
    val canPostPromoted: Boolean? = null,
    val watchNodes: Int = 0,
    val watchReachable: Boolean = false,
    /** A ping from the checklist was answered. */
    val watchPingAnswered: Boolean = false,
    val tts: TtsCheck = TtsCheck.CHECKING,
)

/** One checklist row before localisation. */
data class SetupCheck(val item: SetupItem, val status: SetupStatus, @StringRes val detail: Int)

/** Pure status computation of the setup checklist (one row per [SetupItem], in declaration order). */
object SetupChecks {
    fun compute(s: SetupSnapshot): List<SetupCheck> = SetupItem.entries.map { item ->
        when (item) {
            SetupItem.BLUETOOTH -> when {
                !s.bluetoothGranted -> SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_bt_missing)
                !s.bluetoothOn -> SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_bt_off)
                else -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_bt_ok)
            }
            SetupItem.NOTIFICATIONS -> when {
                !s.notificationPermission -> SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_notif_missing)
                !s.notificationsEnabled -> SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_notif_disabled)
                !s.alarmChannelEnabled -> SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_notif_alarm_channel)
                else -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_notif_ok)
            }
            SetupItem.LOCATION -> when {
                s.fineLocation && !s.locationEnabled -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_loc_off)
                s.fineLocation -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_loc_ok)
                s.coarseLocation -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_loc_coarse)
                else -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_loc_missing)
            }
            SetupItem.BATTERY_OPTIMISATION ->
                if (s.ignoringBatteryOptimisations) SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_battery_ok)
                else SetupCheck(item, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_battery_missing)
            SetupItem.LIVE_UPDATES -> when {
                s.sdkInt < 36 || s.canPostPromoted == null -> SetupCheck(item, SetupStatus.UNKNOWN, R.string.ft_setup_detail_live_unsupported)
                s.canPostPromoted && s.notificationsEnabled -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_live_ok)
                else -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_live_off)
            }
            SetupItem.WATCH_FULL_SCREEN_ALARMS -> SetupCheck(item, SetupStatus.UNKNOWN, R.string.ft_setup_detail_watch_fullscreen)
            SetupItem.WATCH_APP -> when {
                s.watchReachable || s.watchPingAnswered -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_watch_ok)
                s.watchNodes == 0 -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_watch_none)
                else -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_watch_unreachable)
            }
            SetupItem.TTS_LANGUAGE -> when (s.tts) {
                TtsCheck.OK -> SetupCheck(item, SetupStatus.OK, R.string.ft_setup_detail_tts_ok)
                TtsCheck.NO_CZECH_OR_SLOVAK -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_tts_missing)
                TtsCheck.FAILED -> SetupCheck(item, SetupStatus.RECOMMENDED, R.string.ft_setup_detail_tts_failed)
                TtsCheck.CHECKING -> SetupCheck(item, SetupStatus.UNKNOWN, R.string.ft_setup_detail_tts_checking)
            }
        }
    }

    fun toUiState(checks: List<SetupCheck>, text: TextResolver): PermissionsUiState =
        PermissionsUiState(checks.map { SetupItemState(it.item, it.status, text.get(it.detail)) })

    /** Language tags that count as "Czech or Slovak speech works". */
    fun isCzechOrSlovak(languageTag: String): Boolean {
        val lang = languageTag.substringBefore('-').substringBefore('_').lowercase()
        return lang == "cs" || lang == "sk" || lang == "ces" || lang == "cze" || lang == "slk" || lang == "slo"
    }
}
