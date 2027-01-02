package app.fieldtick.model

/** Where a setting is stored. */
enum class SettingStore(val label: String) {
    /** [AppSettings], DataStore keys `section.field` (backed up and restored). */
    APP_SETTINGS("App settings"),
    /** The app-shell `UiPrefs` DataStore file (not backed up). */
    UI_PREFS("UI preferences"),
}

enum class SettingType { BOOLEAN, INT, LONG, DOUBLE, FLOAT, STRING, ENUM, STRING_SET }

/**
 * One persisted setting: the single description from which docs/SETTINGS.md is generated and against which tests
 * check the real defaults.
 *
 * @property key stored key name (never rename: it is the persisted format)
 * @property default the default value (enum: the constant; set: a set of constants; null: no value / system default)
 * @property screen string-resource names of the screens and groups leading to the setting, from "Settings" down
 *   (e.g. `sound_title`, `sound_announce_header`); empty = not a user-facing setting (internal state)
 * @property titleRes string-resource name of the row title
 * @property summaryRes string-resource name of the row summary, if it has one
 * @property read reads the live value from an [AppSettings] (APP_SETTINGS entries), to prove [default]
 */
class SettingDescriptor(
    val key: String,
    val store: SettingStore,
    val type: SettingType,
    val default: Any?,
    val screen: List<String>,
    val titleRes: String,
    val summaryRes: String? = null,
    val unit: String = "",
    val read: ((AppSettings) -> Any?)? = null,
) {
    /** The value as it is persisted (enums by name), for comparison with the DataStore contents. */
    val storedDefault: Any? get() = when (val d = default) {
        is Enum<*> -> d.name
        is Set<*> -> d.map { (it as? Enum<*>)?.name ?: it.toString() }.toSet()
        else -> d
    }
}

/**
 * Registry of the user-facing and shell settings. [UiDefaults] are what `UiPrefs` uses as its defaults (single source
 * of truth); the [AppSettings] defaults stay on the data classes and are proven equal by `SettingsRegistryTest`
 * (core:data), which also proves the keys against `SettingsCodec`. docs/SETTINGS.md is generated from this list.
 *
 * To add a setting: add the field and its default where it lives, add one descriptor here, run
 * `./gradlew generateDocs`. The tests fail until the registry matches the code.
 */
object SettingsRegistry {
    /** Defaults of the app-shell preferences; `app.fieldtick.prefs.UiPrefs` is declared with these. */
    object UiDefaults {
        const val ONBOARDING_DONE = false
        const val SAFETY_ACCEPTED = false
        const val DEVELOPER_MODE = false
        const val EXPERIMENTAL_DETECTORS = true
        const val SIMULATOR_ENABLED = false
        /** The built-in simulator spikes on its own (demo hotspots); off so a steady background is the default. */
        const val SIMULATOR_HOTSPOTS = false
        /** Raw capture writes detector frames to a file; off unless the user opts in for debugging. */
        const val RAW_CAPTURE = false
        const val CHART_LOG = false
        /** The all-surveys heat map on the Map tab: off until the user switches it on in the layers sheet. */
        const val HEAT_HISTORY_ENABLED = false
        /** What colours a heat-map cell: `MAX` (hottest sample) or `MEAN`. */
        const val HEAT_HISTORY_STAT = "MAX"
        const val HEAT_HISTORY_OPACITY = 0.7f
        /** Only surveys of the last N days; 0 = all time. */
        const val HEAT_HISTORY_RANGE_DAYS = 0
        /** Coverage layer on the Map tab (the ground the detector's footprint has swept): off until switched on in the layers sheet. */
        const val COVERAGE_ENABLED = false
        /** Which surveys the coverage layer shows: `ALL` recorded surveys or only the `SESSION` being recorded. */
        const val COVERAGE_SCOPE = "ALL"
        /** Footprint radius, metres: how far from the detector a source would be noticed while walking (a 6 m wide strip). */
        const val COVERAGE_FOOTPRINT_M = 3.0f
        /** Sweep helper: distance between neighbouring lines, metres (a little less than the footprint width, so strips overlap). */
        const val SWEEP_SPACING_M = 4.0f
        /** Sweep helper: speak "next line" and "off the line" cues (off until the user asks for them). */
        const val SWEEP_AUDIO_CUES = false
        /** Navigate to: speak distance and direction (off until the user asks for it). */
        const val NAV_VOICE_GUIDANCE = false
        /** Map search: also ask the public OpenStreetMap geocoders (Photon, Nominatim) for places while typing; sends the typed text. */
        const val MAP_ONLINE_SEARCH = true
        /** Map tab layers (own data): switched on until the user switches them off; kept across restarts. */
        const val MAP_SHOW_TRACK = true
        const val MAP_SHOW_HEAT = true
        const val MAP_SHOW_FINDS = true
        const val MAP_SHOW_CUSTOM = true
        /** Map tab: the optional terrain rasters of the Base map page; off until switched on. */
        const val MAP_SHOW_LIDAR = false
        const val MAP_SHOW_TERRAIN = false
        const val MAP_SHOW_TOURIST = false
        /** Map tab: LiDAR opacity (the layers sheet's slider); 0.65 is what the layer was always drawn with. */
        const val MAP_LIDAR_OPACITY = 0.65f
        /** Map tab: the geology overlay (Macrostrat bedrock) and its opacity; off until switched on. */
        const val MAP_SHOW_GEOLOGY = false
        const val MAP_GEOLOGY_OPACITY = 0.6f
        /** Map tab: the Czech protected-areas overlay (AOPK ČR: protected areas and Natura 2000); off until switched on. */
        const val MAP_SHOW_PROTECTED_AREAS = false
        /** Map tab: the ČÚZK cadastral parcels overlay and the ZABAGED contour lines overlay (Czechia only); off until switched on. */
        const val MAP_SHOW_CADASTRE = false
        const val MAP_SHOW_CONTOURS = false
        /** Map tab: the row of quick switches under the top bar. */
        const val MAP_QUICK_CHIPS = true
        /** Map tab: the pinned quick switches, comma-separated layer ids (at most four; empty = none pinned). */
        const val MAP_PINNED_LAYERS = "finds,track,survey_heat,coverage"
        /** Map tab: sections of the Prospecting page the user opened (`id:1`) or closed (`id:0`), comma-separated. */
        const val MAP_SECTIONS = ""
        const val MAP_ACTIVE_STYLE = ""
        const val MAP_USER_STYLES = ""
        /** Map tab: the on-map legend is open (it starts collapsed to a small pill). */
        const val MAP_LEGEND_OPEN = false
        /** Map tab: the historic imagery layer is on, the epoch (catalogue id, empty = none chosen yet) and its opacity. */
        const val MAP_SHOW_HISTORIC = false
        const val MAP_HISTORIC_EPOCH = ""
        const val MAP_HISTORIC_OPACITY = 0.85f
        /** Map tab: keep the current roads, boundaries and labels of the base map on top of the historic imagery. */
        const val MAP_HISTORIC_ROADS = true
        /** Map tab: the tilted 3D view (tilted camera over relief shading) is on. The camera tilt itself is not remembered. */
        const val MAP_3D_ENABLED = false
        /** Map tab: relief strength of the tilted 3D view, 1x to 3x. */
        const val MAP_3D_EXAGGERATION = 1.5f
        /** Car survey mode (docs/design/CAR_MODE.md). */
        const val CAR_BIN_DISTANCE_M = 25
        const val CAR_TOO_FAST_KMH = 50
        const val CAR_VOICE_CUES = true
        const val CAR_SUGGEST_ENTER = true
        const val CAR_PASSENGER = false
        const val CAR_SUGGEST_NEVER = false
        const val CAR_THEME = "dark"
        const val CAR_SUGGEST_DISMISSALS = ""
        /** After a crash, offer to share a bug report on the next launch (nothing is sent without the user's tap). */
        const val CRASH_PROMPT = true
        /** Launch counter for the one-time "Report it on GitHub" tip (internal state). */
        const val APP_STARTS = 0
        const val FEEDBACK_TIP_DISMISSED = false
        /** Check source: stop counting once the net rate's relative 1σ uncertainty is this many percent. */
        const val CHECK_SOURCE_TARGET_PERCENT = 3f
        /** Check source: time cap of the source phase, minutes. */
        const val CHECK_SOURCE_MAX_MINUTES = 10
        /** Check source: a run this many percent off the reference is flagged; 0 turns the percent test off. */
        const val CHECK_SOURCE_DRIFT_PERCENT = 10
        /** Check source: a run this many σ off the reference is flagged. */
        const val CHECK_SOURCE_DRIFT_SIGMA = 3f
        /** Check source: the first N runs of a detector and source make up its reference. */
        const val CHECK_SOURCE_REFERENCE_RUNS = 3
        /** Check source: monthly-style reminder notification, off until the user opts in. */
        const val CHECK_SOURCE_REMINDER = false
        const val CHECK_SOURCE_REMINDER_DAYS = 30
        /** Check source: when the last reminder was posted (epoch ms; internal, so a reminder is not repeated daily). */
        const val CHECK_SOURCE_REMINDER_LAST = 0L
        /** Group mode: how this install appears to friends, what is shared and which transports are used. */
        const val GROUP_DISPLAY_NAME = ""
        /** ARGB of the first palette colour (0xFF56B4E9). */
        const val GROUP_COLOUR = -11094807
        const val GROUP_AUTO_SHARE_FINDS = true
        const val GROUP_SHARE_ALARMS = true
        /** A friend's high alarm notifies only when the user opts in. */
        const val GROUP_NOTIFY_MEMBER_ALARMS = false
        const val GROUP_MIRROR_TO_WATCH = false
        const val GROUP_TRANSPORT_NEARBY = true
        const val GROUP_TRANSPORT_LAN = true
        /** Group members may share my finds and tracks in public destinations (Žhavá místa, public cards); off until I allow it. */
        const val GROUP_ALLOW_PUBLIC_SHARING = false
        const val GROUP_FETCH_THUMBNAILS = true
        /**
         * Details a sample label shows, remembered from the last print (bit mask of `LabelFields`: 1 label ID, 2 name,
         * 4 person, 8 date and time, 16 location, 32 radiation chain, 64 dose rate, 128 note). Default 75 = ID, name,
         * date and time, dose rate; location is OFF by default because labels travel with the samples.
         */
        const val LABEL_FIELDS_MASK = 75
    }

    private fun app(
        key: String, type: SettingType, default: Any?, screen: List<String>, title: String, summary: String? = null,
        unit: String = "", read: (AppSettings) -> Any?,
    ) = SettingDescriptor(key, SettingStore.APP_SETTINGS, type, default, screen, title, summary, unit, read)

    private fun ui(key: String, type: SettingType, default: Any?, screen: List<String>, title: String, summary: String? = null) =
        SettingDescriptor(key, SettingStore.UI_PREFS, type, default, screen, title, summary)

    private val d = AppSettings()
    private val alarms = listOf("settings_title", "alarms_title")
    private val sound = listOf("settings_title", "sound_title")
    private val display = listOf("settings_title", "display_title")
    private val watch = listOf("settings_title", "watch_title")
    private val map = listOf("settings_title", "map_title")
    private val sharing = listOf("settings_title", "sharing_title")
    private val diag = listOf("settings_title", "diag_title")
    private val privacy = listOf("settings_title", "privacy_title")
    private val group = listOf("settings_title", "ft_grp_title")
    private val device = listOf("settings_title", "device_title")
    private val checkSource = listOf("settings_title", "device_title", "ft_cs_title")
    private val doseLog = listOf("settings_title", "ft_dl_title")

    val all: List<SettingDescriptor> = listOf(
        // ---- Alarms
        app("alarm.doseRateNotice", SettingType.DOUBLE, d.alarm.doseRateNotice, alarms + "alarms_ladder_header", "alarms_level_notice", unit = "µSv/h") { it.alarm.doseRateNotice },
        app("alarm.doseRateWarning", SettingType.DOUBLE, d.alarm.doseRateWarning, alarms + "alarms_ladder_header", "alarms_level_warning", unit = "µSv/h") { it.alarm.doseRateWarning },
        app("alarm.doseRateDanger", SettingType.DOUBLE, d.alarm.doseRateDanger, alarms + "alarms_ladder_header", "alarms_level_danger", unit = "µSv/h") { it.alarm.doseRateDanger },
        app("alarm.relativeEnabled", SettingType.BOOLEAN, d.alarm.relativeEnabled, alarms + "alarms_relative_header", "alarms_relative_enabled") { it.alarm.relativeEnabled },
        app("alarm.relativeInteresting", SettingType.DOUBLE, d.alarm.relativeInteresting, alarms + "alarms_relative_header", "alarms_relative_interesting", "alarms_relative_interesting_summary", "× background") { it.alarm.relativeInteresting },
        app("alarm.relativeHot", SettingType.DOUBLE, d.alarm.relativeHot, alarms + "alarms_relative_header", "alarms_relative_hot", "alarms_relative_hot_summary", "× background") { it.alarm.relativeHot },
        app("alarm.hotspotEnabled", SettingType.BOOLEAN, d.alarm.hotspotEnabled, alarms + "alarms_hotspot_header", "alarms_hotspot_enabled", "alarms_hotspot_enabled_summary") { it.alarm.hotspotEnabled },
        app("alarm.hotspotSigma", SettingType.DOUBLE, d.alarm.hotspotSigma, alarms + "alarms_hotspot_header", "alarms_hotspot_sigma", unit = "σ") { it.alarm.hotspotSigma },
        app("alarm.sessionDoseEnabled", SettingType.BOOLEAN, d.alarm.sessionDoseEnabled, alarms + "alarms_session_header", "alarms_session_enabled", "alarms_session_enabled_summary") { it.alarm.sessionDoseEnabled },
        app("alarm.sessionDoseMicroSv", SettingType.DOUBLE, d.alarm.sessionDoseMicroSv, alarms + "alarms_session_header", "alarms_session_limit", unit = "µSv") { it.alarm.sessionDoseMicroSv },
        app("alarm.noDataWarnMs", SettingType.LONG, d.alarm.noDataWarnMs, alarms + "alarms_watchdog_header", "alarms_watchdog_warn", unit = "ms") { it.alarm.noDataWarnMs },
        app("alarm.noDataAlarmMs", SettingType.LONG, d.alarm.noDataAlarmMs, alarms + "alarms_watchdog_header", "alarms_watchdog_alarm", unit = "ms") { it.alarm.noDataAlarmMs },
        app("alarm.connectionAlertsEnabled", SettingType.BOOLEAN, d.alarm.connectionAlertsEnabled, alarms + "alarms_watchdog_header", "alarms_watchdog_alerts", "alarms_watchdog_alerts_summary") { it.alarm.connectionAlertsEnabled },
        app("alarm.connectionAlertsOnWatch", SettingType.BOOLEAN, d.alarm.connectionAlertsOnWatch, alarms + "alarms_watchdog_header", "alarms_watchdog_alerts_watch", "alarms_watchdog_alerts_watch_summary") { it.alarm.connectionAlertsOnWatch },
        app("alarm.connectionReAlertMs", SettingType.LONG, d.alarm.connectionReAlertMs, alarms + "alarms_watchdog_header", "alarms_watchdog_realert", "alarms_watchdog_realert_summary", unit = "ms") { it.alarm.connectionReAlertMs },
        app("alarm.announceReconnect", SettingType.BOOLEAN, d.alarm.announceReconnect, alarms + "alarms_watchdog_header", "alarms_watchdog_reconnect", "alarms_watchdog_reconnect_summary") { it.alarm.announceReconnect },
        app("alarm.detectorBatteryWarnPct", SettingType.INT, d.alarm.detectorBatteryWarnPct, alarms + "alarms_battery_header", "alarms_battery_detector", unit = "% (warning)") { it.alarm.detectorBatteryWarnPct },
        app("alarm.detectorBatteryCriticalPct", SettingType.INT, d.alarm.detectorBatteryCriticalPct, alarms + "alarms_battery_header", "alarms_battery_detector", unit = "% (critical)") { it.alarm.detectorBatteryCriticalPct },
        app("alarm.phoneBatteryWarnPct", SettingType.INT, d.alarm.phoneBatteryWarnPct, alarms + "alarms_battery_header", "alarms_battery_phone", unit = "% (warning)") { it.alarm.phoneBatteryWarnPct },
        app("alarm.phoneBatteryCriticalPct", SettingType.INT, d.alarm.phoneBatteryCriticalPct, alarms + "alarms_battery_header", "alarms_battery_phone", unit = "% (critical)") { it.alarm.phoneBatteryCriticalPct },
        app("alarm.writeDeviceAlarms", SettingType.BOOLEAN, d.alarm.writeDeviceAlarms, alarms + "alarms_device_header", "alarms_device_write") { it.alarm.writeDeviceAlarms },
        app("alarm.peakLocatorAvailable", SettingType.BOOLEAN, d.alarm.peakLocatorAvailable, alarms + "alarms_peak_header", "alarms_peak_available", "alarms_peak_available_summary") { it.alarm.peakLocatorAvailable },
        app("alarm.peakLocatorEnabled", SettingType.BOOLEAN, d.alarm.peakLocatorEnabled, alarms + "alarms_peak_header", "alarms_peak_enabled", "alarms_peak_enabled_summary") { it.alarm.peakLocatorEnabled },
        app("alarm.peakLocatorSpeak", SettingType.BOOLEAN, d.alarm.peakLocatorSpeak, alarms + "alarms_peak_header", "alarms_peak_speak", "alarms_peak_speak_summary") { it.alarm.peakLocatorSpeak },
        // ---- Sound & speech
        app("audio.soundMode", SettingType.ENUM, d.audio.soundMode, sound + "sound_mode_header", "sound_mode_header") { it.audio.soundMode },
        app("audio.soundProfile", SettingType.STRING, d.audio.soundProfile, sound + "sound_profiles_header", "sound_profiles_active", "sound_profiles_active_summary") { it.audio.soundProfile },
        app("audio.soundProfiles", SettingType.STRING, d.audio.soundProfiles, sound + "sound_profiles_header", "sound_profiles_edits", "sound_profiles_edits_summary") { it.audio.soundProfiles },
        app("audio.volume", SettingType.FLOAT, d.audio.volume, sound, "sound_volume", unit = "0–1") { it.audio.volume },
        app("audio.announceEnabled", SettingType.BOOLEAN, d.audio.announceEnabled, sound + "sound_announce_header", "sound_announce_enabled") { it.audio.announceEnabled },
        app("audio.announceIntervalS", SettingType.INT, d.audio.announceIntervalS, sound + "sound_announce_header", "sound_announce_interval", unit = "s") { it.audio.announceIntervalS },
        app("audio.announceMinChangePct", SettingType.INT, d.audio.announceMinChangePct, sound + "sound_announce_header", "sound_announce_min_change", unit = "%") { it.audio.announceMinChangePct },
        app("audio.announceItems", SettingType.STRING_SET, d.audio.announceItems, sound + "sound_announce_header", "sound_announce_items", "sound_announce_items_summary") { it.audio.announceItems },
        app("audio.headsetButtonAnnounces", SettingType.BOOLEAN, d.audio.headsetButtonAnnounces, sound + "sound_handsfree_header", "sound_headset_button") { it.audio.headsetButtonAnnounces },
        app("audio.alarmsOnPhoneSpeaker", SettingType.BOOLEAN, d.audio.alarmsOnPhoneSpeaker, sound + "sound_handsfree_header", "sound_phone_speaker") { it.audio.alarmsOnPhoneSpeaker },
        app("audio.ttsLanguageTag", SettingType.STRING, d.audio.ttsLanguageTag, sound + "tts_header", "tts_language") { it.audio.ttsLanguageTag },
        app("audio.speechRate", SettingType.FLOAT, d.audio.speechRate, sound + "tts_header", "tts_rate", unit = "×") { it.audio.speechRate },
        ui("ttsEngine", SettingType.STRING, null, sound + "tts_header", "tts_engine"),
        app("watch.speaker", SettingType.ENUM, d.watch.speaker, sound + "sound_handsfree_header", "sound_watch_speaker", "sound_watch_speaker_summary") { it.watch.speaker },
        // ---- Display
        app("display.hero", SettingType.ENUM, d.display.hero, display + "display_reading_header", "display_hero", "display_hero_summary") { it.display.hero },
        app("display.doseRateUnit", SettingType.ENUM, d.display.doseRateUnit, display + "display_reading_header", "display_unit") { it.display.doseRateUnit },
        app("display.sunlightMode", SettingType.BOOLEAN, d.display.sunlightMode, display + "display_outdoor_header", "display_sunlight", "display_sunlight_summary") { it.display.sunlightMode },
        app("display.gloveMode", SettingType.BOOLEAN, d.display.gloveMode, display + "display_outdoor_header", "display_glove", "display_glove_summary") { it.display.gloveMode },
        app("display.keepScreenOn", SettingType.BOOLEAN, d.display.keepScreenOn, display + "display_outdoor_header", "display_keep_on", "display_keep_on_summary") { it.display.keepScreenOn },
        app("display.appearance", SettingType.ENUM, d.display.appearance, display + "display_appearance_header", "display_appearance", "display_appearance_summary") { it.display.appearance },
        app("display.dynamicColor", SettingType.BOOLEAN, d.display.dynamicColor, display + "display_appearance_header", "display_dynamic", "display_dynamic_summary") { it.display.dynamicColor },
        app("display.pictureInPicture", SettingType.BOOLEAN, d.display.pictureInPicture, display + "quick_header", "display_pip", "display_pip_summary") { it.display.pictureInPicture },
        // Lives on the Detector screen (not Display): it decides what the Live hero shows of the detector's reading.
        app("display.valueDisplay", SettingType.ENUM, d.display.valueDisplay, device + "device_value_header", "device_value_display", "device_value_display_summary") { it.display.valueDisplay },
        // ---- Watch
        app("watch.hapticGeiger", SettingType.BOOLEAN, d.watch.hapticGeiger, watch + "watch_on_watch_header", "watch_haptic_geiger") { it.watch.hapticGeiger },
        app("watch.relayHz", SettingType.INT, d.watch.relayHz, watch + "watch_on_watch_header", "watch_relay", unit = "Hz") { it.watch.relayHz },
        app("watch.speakerChangedAtMs", SettingType.LONG, d.watch.speakerChangedAtMs, emptyList(), "sound_watch_speaker", unit = "epoch ms") { it.watch.speakerChangedAtMs },
        // ---- Map
        app("map.style", SettingType.ENUM, d.map.style, map, "map_style", "map_style_summary") { it.map.style },
        app("map.heatCellMeters", SettingType.INT, d.map.heatCellMeters, map, "map_heat_cell", "map_heat_cell_summary", "m") { it.map.heatCellMeters },
        app("map.recordTrack", SettingType.BOOLEAN, d.map.recordTrack, map, "map_record_track", "map_record_track_summary") { it.map.recordTrack },
        app("map.spectraAlongWalk", SettingType.BOOLEAN, d.map.spectraAlongWalk, map, "map_spectra_walk", "map_spectra_walk_summary") { it.map.spectraAlongWalk },
        app("map.spectraIntervalS", SettingType.INT, d.map.spectraIntervalS, map, "map_spectra_interval", "map_spectra_interval_summary", "s") { it.map.spectraIntervalS },
        // ---- Sharing
        app("sharing.privateByDefault", SettingType.BOOLEAN, d.sharing.privateByDefault, sharing + "sharing_privacy_header", "sharing_private_default", "sharing_private_default_summary") { it.sharing.privateByDefault },
        app("sharing.sharePrivateFindsViaMqtt", SettingType.BOOLEAN, d.sharing.sharePrivateFindsViaMqtt, sharing + "sharing_privacy_header", "sharing_private_finds_mqtt", "sharing_private_finds_mqtt_summary") { it.sharing.sharePrivateFindsViaMqtt },
        app("sharing.blurMeters", SettingType.INT, d.sharing.blurMeters, sharing + "sharing_privacy_header", "sharing_blur", "sharing_blur_summary", "m") { it.sharing.blurMeters },
        app("sharing.trimStartEndMeters", SettingType.INT, d.sharing.trimStartEndMeters, sharing + "sharing_privacy_header", "sharing_trim_distance", "sharing_trim_distance_summary", "m") { it.sharing.trimStartEndMeters },
        app("sharing.trimStartEndMinutes", SettingType.INT, d.sharing.trimStartEndMinutes, sharing + "sharing_privacy_header", "sharing_trim_time", "sharing_trim_time_summary", "min") { it.sharing.trimStartEndMinutes },
        app("sharing.observerName", SettingType.STRING, d.sharing.observerName, sharing + "sharing_identity_header", "sharing_observer", "sharing_observer_summary") { it.sharing.observerName },
        // ---- Dose log (Records › Dose log, also reachable from Settings); the log itself is derived from the sessions in the database
        app("doseLog.startDate", SettingType.STRING, d.doseLog.startDate, doseLog + "ft_dl_set_header_counting", "ft_dl_set_start", "ft_dl_set_start_summary") { it.doseLog.startDate },
        app("doseLog.includeImported", SettingType.BOOLEAN, d.doseLog.includeImported, doseLog + "ft_dl_set_header_counting", "ft_dl_set_imported", "ft_dl_set_imported_summary") { it.doseLog.includeImported },
        app("doseLog.backgroundMicroSvH", SettingType.DOUBLE, d.doseLog.backgroundMicroSvH, doseLog + "ft_dl_set_header_reference", "ft_dl_set_background", "ft_dl_set_background_summary", "µSv/h") { it.doseLog.backgroundMicroSvH },
        app("doseLog.dayLevelMicroSv", SettingType.DOUBLE, d.doseLog.dayLevelMicroSv, doseLog + "ft_dl_set_header_levels", "ft_dl_set_level_day", "ft_dl_set_levels_summary", "µSv") { it.doseLog.dayLevelMicroSv },
        app("doseLog.monthLevelMicroSv", SettingType.DOUBLE, d.doseLog.monthLevelMicroSv, doseLog + "ft_dl_set_header_levels", "ft_dl_set_level_month", "ft_dl_set_levels_summary", "µSv") { it.doseLog.monthLevelMicroSv },
        app("doseLog.yearLevelMicroSv", SettingType.DOUBLE, d.doseLog.yearLevelMicroSv, doseLog + "ft_dl_set_header_levels", "ft_dl_set_level_year", "ft_dl_set_levels_summary", "µSv") { it.doseLog.yearLevelMicroSv },
        // ---- Diagnostics (UI preferences)
        ui("rawCapture", SettingType.BOOLEAN, UiDefaults.RAW_CAPTURE, diag + "diag_captures_header", "diag_capture", "diag_capture_summary"),
        ui("experimentalDetectors", SettingType.BOOLEAN, UiDefaults.EXPERIMENTAL_DETECTORS, diag + "diag_detectors_header", "diag_experimental_detectors", "diag_experimental_detectors_summary"),
        ui("crashPrompt", SettingType.BOOLEAN, UiDefaults.CRASH_PROMPT, diag + "diag_crash_header", "diag_crash_prompt", "diag_crash_prompt_summary"),
        ui("developerMode", SettingType.BOOLEAN, UiDefaults.DEVELOPER_MODE, diag + "diag_developer_header", "diag_developer", "diag_developer_summary"),
        ui("simulatorEnabled", SettingType.BOOLEAN, UiDefaults.SIMULATOR_ENABLED, diag + "diag_developer_header", "diag_simulator", "diag_simulator_summary"),
        ui("simulatorHotspots", SettingType.BOOLEAN, UiDefaults.SIMULATOR_HOTSPOTS, diag + "diag_developer_header", "diag_sim_hotspots", "diag_sim_hotspots_summary"),
        // ---- Detector › Check source (UI preferences; the log itself is in the database and in backups)
        ui("checkSourceTargetPercent", SettingType.FLOAT, UiDefaults.CHECK_SOURCE_TARGET_PERCENT, checkSource + "ft_cs_settings_counting_header", "ft_cs_set_target", "ft_cs_set_target_summary"),
        ui("checkSourceMaxMinutes", SettingType.INT, UiDefaults.CHECK_SOURCE_MAX_MINUTES, checkSource + "ft_cs_settings_counting_header", "ft_cs_set_max_minutes", "ft_cs_set_max_minutes_summary"),
        ui("checkSourceReferenceRuns", SettingType.INT, UiDefaults.CHECK_SOURCE_REFERENCE_RUNS, checkSource + "ft_cs_settings_drift_header", "ft_cs_set_reference_runs", "ft_cs_set_reference_runs_summary"),
        ui("checkSourceDriftPercent", SettingType.INT, UiDefaults.CHECK_SOURCE_DRIFT_PERCENT, checkSource + "ft_cs_settings_drift_header", "ft_cs_set_drift_percent", "ft_cs_set_drift_percent_summary"),
        ui("checkSourceDriftSigma", SettingType.FLOAT, UiDefaults.CHECK_SOURCE_DRIFT_SIGMA, checkSource + "ft_cs_settings_drift_header", "ft_cs_set_drift_sigma", "ft_cs_set_drift_sigma_summary"),
        ui("checkSourceReminder", SettingType.BOOLEAN, UiDefaults.CHECK_SOURCE_REMINDER, checkSource + "ft_cs_settings_reminder_header", "ft_cs_set_reminder", "ft_cs_set_reminder_summary"),
        ui("checkSourceReminderDays", SettingType.INT, UiDefaults.CHECK_SOURCE_REMINDER_DAYS, checkSource + "ft_cs_settings_reminder_header", "ft_cs_set_reminder_days", "ft_cs_set_reminder_days_summary"),
        // ---- Internal state (no screen)
        ui("onboardingDone", SettingType.BOOLEAN, UiDefaults.ONBOARDING_DONE, emptyList(), "settings_title"),
        ui("safetyAccepted", SettingType.BOOLEAN, UiDefaults.SAFETY_ACCEPTED, emptyList(), "settings_title"),
        ui("appStarts", SettingType.INT, UiDefaults.APP_STARTS, emptyList(), "settings_title"),
        ui("feedbackTipDismissed", SettingType.BOOLEAN, UiDefaults.FEEDBACK_TIP_DISMISSED, emptyList(), "settings_title"),
        ui("chartRange", SettingType.STRING, null, emptyList(), "settings_title"),
        ui("chartLog", SettingType.BOOLEAN, UiDefaults.CHART_LOG, emptyList(), "settings_title"),
        ui("checkSourceReminderLast", SettingType.LONG, UiDefaults.CHECK_SOURCE_REMINDER_LAST, emptyList(), "settings_title"),
        // ---- Group mode (identity and keys are never settings and never exported)
        ui("group.displayName", SettingType.STRING, UiDefaults.GROUP_DISPLAY_NAME, group + "ft_grp_settings_you", "ft_grp_display_name", "ft_grp_display_name_hint"),
        ui("group.colour", SettingType.INT, UiDefaults.GROUP_COLOUR, group + "ft_grp_settings_you", "ft_grp_colour"),
        ui("group.autoShareFinds", SettingType.BOOLEAN, UiDefaults.GROUP_AUTO_SHARE_FINDS, group + "ft_grp_settings_sharing", "ft_grp_set_auto_finds", "ft_grp_set_auto_finds_sub"),
        ui("group.shareAlarms", SettingType.BOOLEAN, UiDefaults.GROUP_SHARE_ALARMS, group + "ft_grp_settings_sharing", "ft_grp_set_share_alarms", "ft_grp_set_share_alarms_sub"),
        ui("group.notifyMemberAlarms", SettingType.BOOLEAN, UiDefaults.GROUP_NOTIFY_MEMBER_ALARMS, group + "ft_grp_settings_notifications", "ft_grp_set_notify_alarms", "ft_grp_set_notify_alarms_sub"),
        ui("group.mirrorToWatch", SettingType.BOOLEAN, UiDefaults.GROUP_MIRROR_TO_WATCH, group + "ft_grp_settings_notifications", "ft_grp_set_mirror_watch", "ft_grp_set_mirror_watch_sub"),
        ui("group.transportNearby", SettingType.BOOLEAN, UiDefaults.GROUP_TRANSPORT_NEARBY, group + "ft_grp_settings_transports", "ft_grp_set_nearby", "ft_grp_set_nearby_sub"),
        ui("group.fetchThumbnails", SettingType.BOOLEAN, UiDefaults.GROUP_FETCH_THUMBNAILS, group + "ft_grp_settings_sharing", "ft_grp_set_thumbs", "ft_grp_set_thumbs_sub"),
        ui("group.allowPublicSharing", SettingType.BOOLEAN, UiDefaults.GROUP_ALLOW_PUBLIC_SHARING, group + "ft_grp_settings_sharing", "ft_grp_set_public", "ft_grp_set_public_sub"),
        ui("group.transportLan", SettingType.BOOLEAN, UiDefaults.GROUP_TRANSPORT_LAN, group + "ft_grp_settings_transports", "ft_grp_set_lan", "ft_grp_set_lan_sub"),
        // Label sheet (Records › Labels): the details chosen for the last print; set in the sheet, not in Settings.
        ui("labelFieldsMask", SettingType.INT, UiDefaults.LABEL_FIELDS_MASK, emptyList(), "settings_title"),
        // Map tab › Layers › Survey history heat map (all recorded surveys; set in the layers sheet, not in Settings).
        ui("heatHistoryEnabled", SettingType.BOOLEAN, UiDefaults.HEAT_HISTORY_ENABLED, emptyList(), "settings_title"),
        ui("heatHistoryStat", SettingType.STRING, UiDefaults.HEAT_HISTORY_STAT, emptyList(), "settings_title"),
        ui("heatHistoryOpacity", SettingType.FLOAT, UiDefaults.HEAT_HISTORY_OPACITY, emptyList(), "settings_title"),
        ui("heatHistoryRangeDays", SettingType.INT, UiDefaults.HEAT_HISTORY_RANGE_DAYS, emptyList(), "settings_title"),
        ui("heatHistoryDevice", SettingType.STRING, null, emptyList(), "settings_title"),
        ui("heatHistorySessions", SettingType.STRING, null, emptyList(), "settings_title"),
        // Map tab › Layers › Coverage, and the sweep helper / navigate-to cards (set there, not in Settings).
        ui("coverageEnabled", SettingType.BOOLEAN, UiDefaults.COVERAGE_ENABLED, emptyList(), "settings_title"),
        ui("coverageScope", SettingType.STRING, UiDefaults.COVERAGE_SCOPE, emptyList(), "settings_title"),
        ui("coverageFootprintM", SettingType.FLOAT, UiDefaults.COVERAGE_FOOTPRINT_M, emptyList(), "settings_title"),
        ui("sweepSpacingM", SettingType.FLOAT, UiDefaults.SWEEP_SPACING_M, emptyList(), "settings_title"),
        ui("sweepAudioCues", SettingType.BOOLEAN, UiDefaults.SWEEP_AUDIO_CUES, emptyList(), "settings_title"),
        ui("navVoiceGuidance", SettingType.BOOLEAN, UiDefaults.NAV_VOICE_GUIDANCE, emptyList(), "settings_title"),
        // Online place search: a switch on the Privacy screen and next to the map search results (privacy notice there).
        ui("mapOnlineSearch", SettingType.BOOLEAN, UiDefaults.MAP_ONLINE_SEARCH, privacy + "privacy_online_header", "privacy_online_search", "privacy_online_search_summary"),
        // Map tab › Base map and Prospecting layers (set in the layers sheet and quick chips, not in Settings).
        ui("mapShowTrack", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_TRACK, emptyList(), "settings_title"),
        ui("mapShowHeat", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_HEAT, emptyList(), "settings_title"),
        ui("mapShowFinds", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_FINDS, emptyList(), "settings_title"),
        ui("mapShowCustom", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_CUSTOM, emptyList(), "settings_title"),
        ui("mapShowLidar", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_LIDAR, emptyList(), "settings_title"),
        ui("mapShowTerrain", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_TERRAIN, emptyList(), "settings_title"),
        ui("mapShowTourist", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_TOURIST, emptyList(), "settings_title"),
        ui("mapLidarOpacity", SettingType.FLOAT, UiDefaults.MAP_LIDAR_OPACITY, emptyList(), "settings_title"),
        ui("mapShowGeology", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_GEOLOGY, emptyList(), "settings_title"),
        ui("mapGeologyOpacity", SettingType.FLOAT, UiDefaults.MAP_GEOLOGY_OPACITY, emptyList(), "settings_title"),
        ui("mapShowProtectedAreas", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_PROTECTED_AREAS, emptyList(), "settings_title"),
        ui("mapShowCadastre", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_CADASTRE, emptyList(), "settings_title"),
        ui("mapShowContours", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_CONTOURS, emptyList(), "settings_title"),
        ui("mapQuickChips", SettingType.BOOLEAN, UiDefaults.MAP_QUICK_CHIPS, emptyList(), "settings_title"),
        ui("mapPinnedLayers", SettingType.STRING, UiDefaults.MAP_PINNED_LAYERS, emptyList(), "settings_title"),
        ui("mapSections", SettingType.STRING, UiDefaults.MAP_SECTIONS, emptyList(), "settings_title"),
        ui("mapActiveStyle", SettingType.STRING, UiDefaults.MAP_ACTIVE_STYLE, emptyList(), "settings_title"),
        ui("mapUserStyles", SettingType.STRING, UiDefaults.MAP_USER_STYLES, emptyList(), "settings_title"),
        ui("mapLegendOpen", SettingType.BOOLEAN, UiDefaults.MAP_LEGEND_OPEN, emptyList(), "settings_title"),
        ui("mapShowHistoric", SettingType.BOOLEAN, UiDefaults.MAP_SHOW_HISTORIC, emptyList(), "settings_title"),
        ui("mapHistoricEpoch", SettingType.STRING, UiDefaults.MAP_HISTORIC_EPOCH, emptyList(), "settings_title"),
        ui("mapHistoricOpacity", SettingType.FLOAT, UiDefaults.MAP_HISTORIC_OPACITY, emptyList(), "settings_title"),
        ui("mapHistoricRoads", SettingType.BOOLEAN, UiDefaults.MAP_HISTORIC_ROADS, emptyList(), "settings_title"),
        ui("map3dEnabled", SettingType.BOOLEAN, UiDefaults.MAP_3D_ENABLED, emptyList(), "settings_title"),
        ui("map3dExaggeration", SettingType.FLOAT, UiDefaults.MAP_3D_EXAGGERATION, emptyList(), "settings_title"),
        // Car mode (set on the car screen's own options, not in Settings): bin length, "too fast" speed, voice cues, suggestion.
        ui("carBinDistanceM", SettingType.INT, UiDefaults.CAR_BIN_DISTANCE_M, emptyList(), "settings_title"),
        ui("carTooFastKmh", SettingType.INT, UiDefaults.CAR_TOO_FAST_KMH, emptyList(), "settings_title"),
        ui("carVoiceCues", SettingType.BOOLEAN, UiDefaults.CAR_VOICE_CUES, emptyList(), "settings_title"),
        ui("carSuggestEnter", SettingType.BOOLEAN, UiDefaults.CAR_SUGGEST_ENTER, emptyList(), "settings_title"),
        ui("carPassenger", SettingType.BOOLEAN, UiDefaults.CAR_PASSENGER, emptyList(), "settings_title"),
        ui("carSuggestNever", SettingType.BOOLEAN, UiDefaults.CAR_SUGGEST_NEVER, emptyList(), "settings_title"),
        ui("carTheme", SettingType.STRING, UiDefaults.CAR_THEME, emptyList(), "settings_title"),
        ui("carSuggestDismissals", SettingType.STRING, UiDefaults.CAR_SUGGEST_DISMISSALS, emptyList(), "settings_title"),
    )
}
