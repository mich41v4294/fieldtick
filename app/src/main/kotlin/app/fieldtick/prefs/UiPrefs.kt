package app.fieldtick.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.fieldtick.data.storage.DataStoreSingleton
import app.fieldtick.data.storage.PrefsDataStores
import app.fieldtick.model.SettingsRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** App-shell preferences that are not part of [app.fieldtick.model.AppSettings] (and not backed up with it). */
data class UiPrefs(
    /** The first-run flow (welcome → safety → permissions) was completed or skipped. */
    val onboardingDone: Boolean = SettingsRegistry.UiDefaults.ONBOARDING_DONE,
    /** The safety note was accepted (shown once). */
    val safetyAccepted: Boolean = SettingsRegistry.UiDefaults.SAFETY_ACCEPTED,
    /** TTS engine package, null = system default. */
    val ttsEngine: String? = null,
    /** Shows developer tools (debug screen, simulator switch, raw capture). Independent of [experimentalDetectors]. */
    val developerMode: Boolean = SettingsRegistry.UiDefaults.DEVELOPER_MODE,
    /**
     * Offers detector drivers still marked experimental (labelled "Experimental" in every picker) and the
     * experimental capabilities of drivers. On by default — including for installs that predate the setting,
     * which have no stored value. Developer mode does not change it; it only unlocks simulators and debug tools.
     */
    val experimentalDetectors: Boolean = SettingsRegistry.UiDefaults.EXPERIMENTAL_DETECTORS,
    /** Offers the built-in simulated RC-110 as a target. */
    val simulatorEnabled: Boolean = SettingsRegistry.UiDefaults.SIMULATOR_ENABLED,
    /** The built-in simulator produces demo hotspots on its own (developer option; off = steady background). */
    val simulatorHotspots: Boolean = SettingsRegistry.UiDefaults.SIMULATOR_HOTSPOTS,
    /** Writes raw DATA_BUF frames to the captures folder (decoder fixtures). */
    val rawCapture: Boolean = SettingsRegistry.UiDefaults.RAW_CAPTURE,
    /** Live chart range name ([app.fieldtick.live.ChartRange]) and scale. */
    val chartRange: String? = null,
    val chartLog: Boolean = SettingsRegistry.UiDefaults.CHART_LOG,
    /** Offers a bug report on the next launch after a crash or ANR ("Don't ask again" turns it off). */
    val crashPrompt: Boolean = SettingsRegistry.UiDefaults.CRASH_PROMPT,
    /** Launches so far (capped); the one-time "Report on GitHub" tip appears from the third. */
    val appStarts: Int = SettingsRegistry.UiDefaults.APP_STARTS,
    /** The "Found a problem? Report it on GitHub" tip was dismissed (or used); it never comes back. */
    val feedbackTipDismissed: Boolean = SettingsRegistry.UiDefaults.FEEDBACK_TIP_DISMISSED,
    /** Map tab: the all-surveys heat map (see [app.fieldtick.map.HeatHistoryPrefs]); [heatHistorySessions] is a comma-separated id list. */
    val heatHistoryEnabled: Boolean = SettingsRegistry.UiDefaults.HEAT_HISTORY_ENABLED,
    val heatHistoryStat: String = SettingsRegistry.UiDefaults.HEAT_HISTORY_STAT,
    val heatHistoryOpacity: Float = SettingsRegistry.UiDefaults.HEAT_HISTORY_OPACITY,
    val heatHistoryRangeDays: Int = SettingsRegistry.UiDefaults.HEAT_HISTORY_RANGE_DAYS,
    val heatHistoryDevice: String? = null,
    val heatHistorySessions: String? = null,
    /** Map tab: coverage layer, sweep helper and navigate-to guidance (see `docs/design/COVERAGE_SWEEP.md`). */
    val coverageEnabled: Boolean = SettingsRegistry.UiDefaults.COVERAGE_ENABLED,
    val coverageScope: String = SettingsRegistry.UiDefaults.COVERAGE_SCOPE,
    val coverageFootprintM: Float = SettingsRegistry.UiDefaults.COVERAGE_FOOTPRINT_M,
    val sweepSpacingM: Float = SettingsRegistry.UiDefaults.SWEEP_SPACING_M,
    val sweepAudioCues: Boolean = SettingsRegistry.UiDefaults.SWEEP_AUDIO_CUES,
    val navVoiceGuidance: Boolean = SettingsRegistry.UiDefaults.NAV_VOICE_GUIDANCE,
    /** Map search also asks the public OSM geocoders (sends the typed text); see `ui/map/search`. */
    val mapOnlineSearch: Boolean = SettingsRegistry.UiDefaults.MAP_ONLINE_SEARCH,
    /** Detector › Check source: counting target, drift limits and the reminder (see [app.fieldtick.signal.CheckSourceConfig]). */
    val checkSourceTargetPercent: Float = SettingsRegistry.UiDefaults.CHECK_SOURCE_TARGET_PERCENT,
    val checkSourceMaxMinutes: Int = SettingsRegistry.UiDefaults.CHECK_SOURCE_MAX_MINUTES,
    val checkSourceReferenceRuns: Int = SettingsRegistry.UiDefaults.CHECK_SOURCE_REFERENCE_RUNS,
    val checkSourceDriftPercent: Int = SettingsRegistry.UiDefaults.CHECK_SOURCE_DRIFT_PERCENT,
    val checkSourceDriftSigma: Float = SettingsRegistry.UiDefaults.CHECK_SOURCE_DRIFT_SIGMA,
    val checkSourceReminder: Boolean = SettingsRegistry.UiDefaults.CHECK_SOURCE_REMINDER,
    val checkSourceReminderDays: Int = SettingsRegistry.UiDefaults.CHECK_SOURCE_REMINDER_DAYS,
    val checkSourceReminderLast: Long = SettingsRegistry.UiDefaults.CHECK_SOURCE_REMINDER_LAST,
    /** Group mode (see `GroupSettingsUi`); the member identity and keys live elsewhere and are never preferences. */
    val groupDisplayName: String = SettingsRegistry.UiDefaults.GROUP_DISPLAY_NAME,
    val groupColour: Int = SettingsRegistry.UiDefaults.GROUP_COLOUR,
    val groupAutoShareFinds: Boolean = SettingsRegistry.UiDefaults.GROUP_AUTO_SHARE_FINDS,
    val groupShareAlarms: Boolean = SettingsRegistry.UiDefaults.GROUP_SHARE_ALARMS,
    val groupNotifyMemberAlarms: Boolean = SettingsRegistry.UiDefaults.GROUP_NOTIFY_MEMBER_ALARMS,
    val groupMirrorToWatch: Boolean = SettingsRegistry.UiDefaults.GROUP_MIRROR_TO_WATCH,
    val groupTransportNearby: Boolean = SettingsRegistry.UiDefaults.GROUP_TRANSPORT_NEARBY,
    val groupTransportLan: Boolean = SettingsRegistry.UiDefaults.GROUP_TRANSPORT_LAN,
    val groupAllowPublicSharing: Boolean = SettingsRegistry.UiDefaults.GROUP_ALLOW_PUBLIC_SHARING,
    val groupFetchThumbnails: Boolean = SettingsRegistry.UiDefaults.GROUP_FETCH_THUMBNAILS,
    /** Details a sample label shows (bit mask of `LabelFields`), remembered from the last print. */
    val labelFieldsMask: Int = SettingsRegistry.UiDefaults.LABEL_FIELDS_MASK,
    /** Map tab layers: own-data switches, terrain rasters, LiDAR opacity, quick chips, section and legend state (see `ui.map.layers`). */
    val mapShowTrack: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_TRACK,
    val mapShowHeat: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_HEAT,
    val mapShowFinds: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_FINDS,
    val mapShowCustom: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_CUSTOM,
    val mapShowLidar: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_LIDAR,
    val mapShowTerrain: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_TERRAIN,
    val mapShowTourist: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_TOURIST,
    val mapLidarOpacity: Float = SettingsRegistry.UiDefaults.MAP_LIDAR_OPACITY,
    val mapShowGeology: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_GEOLOGY,
    val mapGeologyOpacity: Float = SettingsRegistry.UiDefaults.MAP_GEOLOGY_OPACITY,
    val mapShowProtectedAreas: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_PROTECTED_AREAS,
    val mapShowCadastre: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_CADASTRE,
    val mapShowContours: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_CONTOURS,
    val mapQuickChips: Boolean = SettingsRegistry.UiDefaults.MAP_QUICK_CHIPS,
    val mapPinnedLayers: String = SettingsRegistry.UiDefaults.MAP_PINNED_LAYERS,
    val mapSections: String = SettingsRegistry.UiDefaults.MAP_SECTIONS,
    /** Map tab: the map style (preset) the user applied last ("" = none) and their own saved styles (see `app.fieldtick.map.layers.LayerStyles`). */
    val mapActiveStyle: String = SettingsRegistry.UiDefaults.MAP_ACTIVE_STYLE,
    val mapUserStyles: String = SettingsRegistry.UiDefaults.MAP_USER_STYLES,
    val mapLegendOpen: Boolean = SettingsRegistry.UiDefaults.MAP_LEGEND_OPEN,
    val mapShowHistoric: Boolean = SettingsRegistry.UiDefaults.MAP_SHOW_HISTORIC,
    val mapHistoricEpoch: String = SettingsRegistry.UiDefaults.MAP_HISTORIC_EPOCH,
    val mapHistoricOpacity: Float = SettingsRegistry.UiDefaults.MAP_HISTORIC_OPACITY,
    val mapHistoricRoads: Boolean = SettingsRegistry.UiDefaults.MAP_HISTORIC_ROADS,
    /** Map tab: tilted 3D view on / relief strength 1x..3x (see `app.fieldtick.map.terrain3d.Terrain3d`). */
    val map3dEnabled: Boolean = SettingsRegistry.UiDefaults.MAP_3D_ENABLED,
    val map3dExaggeration: Float = SettingsRegistry.UiDefaults.MAP_3D_EXAGGERATION,
    /** Car survey mode (docs/design/CAR_MODE.md): bin length m, "too fast for spot finds" km/h, voice cues, auto-enter suggestion, passenger, muted. */
    val carBinDistanceM: Int = SettingsRegistry.UiDefaults.CAR_BIN_DISTANCE_M,
    val carTooFastKmh: Int = SettingsRegistry.UiDefaults.CAR_TOO_FAST_KMH,
    val carVoiceCues: Boolean = SettingsRegistry.UiDefaults.CAR_VOICE_CUES,
    val carSuggestEnter: Boolean = SettingsRegistry.UiDefaults.CAR_SUGGEST_ENTER,
    val carPassenger: Boolean = SettingsRegistry.UiDefaults.CAR_PASSENGER,
    /** "Never" was chosen on the "open car mode?" question; [carSuggestDismissals] = comma-separated epoch ms of "Not now" (last 24 h). */
    val carSuggestNever: Boolean = SettingsRegistry.UiDefaults.CAR_SUGGEST_NEVER,
    val carSuggestDismissals: String = SettingsRegistry.UiDefaults.CAR_SUGGEST_DISMISSALS,
    /** The car screen's theme: dark, light, or the app's own appearance (the quick switch on the car screen sets it). */
    val carTheme: CarTheme = CarTheme.fromKey(SettingsRegistry.UiDefaults.CAR_THEME) ?: CarTheme.DARK,
)

/** The car screen's theme. DARK and LIGHT beat the app's appearance and sunlight mode; [key] is the stored value. */
enum class CarTheme(val key: String) {
    /** Same as the app (its appearance setting, then the system dark mode). */
    AUTO("auto"),
    DARK("dark"),
    LIGHT("light"),
    ;

    companion object {
        fun fromKey(key: String?): CarTheme? = entries.firstOrNull { it.key == key }
    }
}

/** Small DataStore for [UiPrefs]. One instance per process (see [AppGraph][app.fieldtick.AppGraph]). */
class UiPrefsStore internal constructor(private val store: DataStore<Preferences>) {

    val prefs: Flow<UiPrefs> = store.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map(::read)
        .distinctUntilChanged()

    suspend fun current(): UiPrefs = prefs.first()

    suspend fun update(transform: (UiPrefs) -> UiPrefs) {
        store.edit { p ->
            val next = transform(read(p))
            p[ONBOARDING] = next.onboardingDone
            p[SAFETY] = next.safetyAccepted
            if (next.ttsEngine != null) p[TTS_ENGINE] = next.ttsEngine else p.remove(TTS_ENGINE)
            p[DEVELOPER] = next.developerMode
            p[EXPERIMENTAL_DETECTORS] = next.experimentalDetectors
            p[SIMULATOR] = next.simulatorEnabled
            p[SIMULATOR_HOTSPOTS] = next.simulatorHotspots
            p[RAW_CAPTURE] = next.rawCapture
            if (next.chartRange != null) p[CHART_RANGE] = next.chartRange else p.remove(CHART_RANGE)
            p[CHART_LOG] = next.chartLog
            p[CRASH_PROMPT] = next.crashPrompt
            p[APP_STARTS] = next.appStarts
            p[FEEDBACK_TIP_DISMISSED] = next.feedbackTipDismissed
            p[HEAT_ENABLED] = next.heatHistoryEnabled
            p[HEAT_STAT] = next.heatHistoryStat
            p[HEAT_OPACITY] = next.heatHistoryOpacity
            p[HEAT_RANGE] = next.heatHistoryRangeDays
            if (next.heatHistoryDevice != null) p[HEAT_DEVICE] = next.heatHistoryDevice else p.remove(HEAT_DEVICE)
            if (next.heatHistorySessions != null) p[HEAT_SESSIONS] = next.heatHistorySessions else p.remove(HEAT_SESSIONS)
            p[COV_ENABLED] = next.coverageEnabled
            p[COV_SCOPE] = next.coverageScope
            p[COV_FOOTPRINT] = next.coverageFootprintM
            p[SWEEP_SPACING] = next.sweepSpacingM
            p[SWEEP_AUDIO] = next.sweepAudioCues
            p[NAV_VOICE] = next.navVoiceGuidance
            p[MAP_ONLINE_SEARCH] = next.mapOnlineSearch
            p[CS_TARGET] = next.checkSourceTargetPercent
            p[CS_MAX_MIN] = next.checkSourceMaxMinutes
            p[CS_REF_RUNS] = next.checkSourceReferenceRuns
            p[CS_DRIFT_PCT] = next.checkSourceDriftPercent
            p[CS_DRIFT_SIGMA] = next.checkSourceDriftSigma
            p[CS_REMINDER] = next.checkSourceReminder
            p[CS_REMINDER_DAYS] = next.checkSourceReminderDays
            p[CS_REMINDER_LAST] = next.checkSourceReminderLast
            p[G_NAME] = next.groupDisplayName
            p[G_COLOUR] = next.groupColour
            p[G_AUTO_FINDS] = next.groupAutoShareFinds
            p[G_SHARE_ALARMS] = next.groupShareAlarms
            p[G_NOTIFY_ALARMS] = next.groupNotifyMemberAlarms
            p[G_MIRROR] = next.groupMirrorToWatch
            p[G_NEARBY] = next.groupTransportNearby
            p[G_LAN] = next.groupTransportLan
            p[G_PUBLIC] = next.groupAllowPublicSharing
            p[G_THUMBS] = next.groupFetchThumbnails
            p[LABEL_FIELDS] = next.labelFieldsMask
            p[MAP_TRACK] = next.mapShowTrack
            p[MAP_HEAT] = next.mapShowHeat
            p[MAP_FINDS] = next.mapShowFinds
            p[MAP_CUSTOM] = next.mapShowCustom
            p[MAP_LIDAR] = next.mapShowLidar
            p[MAP_TERRAIN] = next.mapShowTerrain
            p[MAP_TOURIST] = next.mapShowTourist
            p[MAP_LIDAR_OPACITY] = next.mapLidarOpacity
            p[MAP_GEOLOGY] = next.mapShowGeology
            p[MAP_GEOLOGY_OPACITY] = next.mapGeologyOpacity
            p[MAP_PROTECTED_AREAS] = next.mapShowProtectedAreas
            p[MAP_CADASTRE] = next.mapShowCadastre
            p[MAP_CONTOURS] = next.mapShowContours
            p[MAP_QUICK_CHIPS] = next.mapQuickChips
            p[MAP_PINNED] = next.mapPinnedLayers
            p[MAP_SECTIONS] = next.mapSections
            p[MAP_ACTIVE_STYLE] = next.mapActiveStyle
            p[MAP_USER_STYLES] = next.mapUserStyles
            p[MAP_LEGEND_OPEN] = next.mapLegendOpen
            p[MAP_HISTORIC] = next.mapShowHistoric
            p[MAP_HISTORIC_EPOCH] = next.mapHistoricEpoch
            p[MAP_HISTORIC_OPACITY] = next.mapHistoricOpacity
            p[MAP_HISTORIC_ROADS] = next.mapHistoricRoads
            p[MAP_3D_ENABLED] = next.map3dEnabled
            p[MAP_3D_EXAGGERATION] = next.map3dExaggeration
            p[CAR_BIN] = next.carBinDistanceM
            p[CAR_TOO_FAST] = next.carTooFastKmh
            p[CAR_VOICE] = next.carVoiceCues
            p[CAR_SUGGEST] = next.carSuggestEnter
            p[CAR_PASSENGER] = next.carPassenger
            p[CAR_NEVER] = next.carSuggestNever
            p[CAR_DISMISSALS] = next.carSuggestDismissals
            p[CAR_THEME] = next.carTheme.key
            // Replaced by carTheme (read once below as the migration source).
            p.remove(CAR_ALWAYS_DARK)
        }
    }

    private fun read(p: Preferences) = UiPrefs(
        onboardingDone = p[ONBOARDING] ?: UiPrefs().onboardingDone,
        safetyAccepted = p[SAFETY] ?: UiPrefs().safetyAccepted,
        ttsEngine = p[TTS_ENGINE],
        developerMode = p[DEVELOPER] ?: UiPrefs().developerMode,
        experimentalDetectors = p[EXPERIMENTAL_DETECTORS] ?: UiPrefs().experimentalDetectors,
        simulatorEnabled = p[SIMULATOR] ?: UiPrefs().simulatorEnabled,
        simulatorHotspots = p[SIMULATOR_HOTSPOTS] ?: UiPrefs().simulatorHotspots,
        rawCapture = p[RAW_CAPTURE] ?: UiPrefs().rawCapture,
        chartRange = p[CHART_RANGE],
        chartLog = p[CHART_LOG] ?: UiPrefs().chartLog,
        crashPrompt = p[CRASH_PROMPT] ?: UiPrefs().crashPrompt,
        appStarts = p[APP_STARTS] ?: UiPrefs().appStarts,
        feedbackTipDismissed = p[FEEDBACK_TIP_DISMISSED] ?: UiPrefs().feedbackTipDismissed,
        heatHistoryEnabled = p[HEAT_ENABLED] ?: UiPrefs().heatHistoryEnabled,
        heatHistoryStat = p[HEAT_STAT] ?: UiPrefs().heatHistoryStat,
        heatHistoryOpacity = p[HEAT_OPACITY] ?: UiPrefs().heatHistoryOpacity,
        heatHistoryRangeDays = p[HEAT_RANGE] ?: UiPrefs().heatHistoryRangeDays,
        heatHistoryDevice = p[HEAT_DEVICE],
        heatHistorySessions = p[HEAT_SESSIONS],
        coverageEnabled = p[COV_ENABLED] ?: UiPrefs().coverageEnabled,
        coverageScope = p[COV_SCOPE] ?: UiPrefs().coverageScope,
        coverageFootprintM = p[COV_FOOTPRINT] ?: UiPrefs().coverageFootprintM,
        sweepSpacingM = p[SWEEP_SPACING] ?: UiPrefs().sweepSpacingM,
        sweepAudioCues = p[SWEEP_AUDIO] ?: UiPrefs().sweepAudioCues,
        navVoiceGuidance = p[NAV_VOICE] ?: UiPrefs().navVoiceGuidance,
        mapOnlineSearch = p[MAP_ONLINE_SEARCH] ?: UiPrefs().mapOnlineSearch,
        checkSourceTargetPercent = p[CS_TARGET] ?: UiPrefs().checkSourceTargetPercent,
        checkSourceMaxMinutes = p[CS_MAX_MIN] ?: UiPrefs().checkSourceMaxMinutes,
        checkSourceReferenceRuns = p[CS_REF_RUNS] ?: UiPrefs().checkSourceReferenceRuns,
        checkSourceDriftPercent = p[CS_DRIFT_PCT] ?: UiPrefs().checkSourceDriftPercent,
        checkSourceDriftSigma = p[CS_DRIFT_SIGMA] ?: UiPrefs().checkSourceDriftSigma,
        checkSourceReminder = p[CS_REMINDER] ?: UiPrefs().checkSourceReminder,
        checkSourceReminderDays = p[CS_REMINDER_DAYS] ?: UiPrefs().checkSourceReminderDays,
        checkSourceReminderLast = p[CS_REMINDER_LAST] ?: UiPrefs().checkSourceReminderLast,
        groupDisplayName = p[G_NAME] ?: UiPrefs().groupDisplayName,
        groupColour = p[G_COLOUR] ?: UiPrefs().groupColour,
        groupAutoShareFinds = p[G_AUTO_FINDS] ?: UiPrefs().groupAutoShareFinds,
        groupShareAlarms = p[G_SHARE_ALARMS] ?: UiPrefs().groupShareAlarms,
        groupNotifyMemberAlarms = p[G_NOTIFY_ALARMS] ?: UiPrefs().groupNotifyMemberAlarms,
        groupMirrorToWatch = p[G_MIRROR] ?: UiPrefs().groupMirrorToWatch,
        groupTransportNearby = p[G_NEARBY] ?: UiPrefs().groupTransportNearby,
        groupTransportLan = p[G_LAN] ?: UiPrefs().groupTransportLan,
        groupAllowPublicSharing = p[G_PUBLIC] ?: UiPrefs().groupAllowPublicSharing,
        groupFetchThumbnails = p[G_THUMBS] ?: UiPrefs().groupFetchThumbnails,
        labelFieldsMask = p[LABEL_FIELDS] ?: UiPrefs().labelFieldsMask,
        mapShowTrack = p[MAP_TRACK] ?: UiPrefs().mapShowTrack,
        mapShowHeat = p[MAP_HEAT] ?: UiPrefs().mapShowHeat,
        mapShowFinds = p[MAP_FINDS] ?: UiPrefs().mapShowFinds,
        mapShowCustom = p[MAP_CUSTOM] ?: UiPrefs().mapShowCustom,
        mapShowLidar = p[MAP_LIDAR] ?: UiPrefs().mapShowLidar,
        mapShowTerrain = p[MAP_TERRAIN] ?: UiPrefs().mapShowTerrain,
        mapShowTourist = p[MAP_TOURIST] ?: UiPrefs().mapShowTourist,
        mapLidarOpacity = p[MAP_LIDAR_OPACITY] ?: UiPrefs().mapLidarOpacity,
        mapShowGeology = p[MAP_GEOLOGY] ?: UiPrefs().mapShowGeology,
        mapGeologyOpacity = p[MAP_GEOLOGY_OPACITY] ?: UiPrefs().mapGeologyOpacity,
        mapShowProtectedAreas = p[MAP_PROTECTED_AREAS] ?: UiPrefs().mapShowProtectedAreas,
        mapShowCadastre = p[MAP_CADASTRE] ?: UiPrefs().mapShowCadastre,
        mapShowContours = p[MAP_CONTOURS] ?: UiPrefs().mapShowContours,
        mapQuickChips = p[MAP_QUICK_CHIPS] ?: UiPrefs().mapQuickChips,
        mapPinnedLayers = p[MAP_PINNED] ?: UiPrefs().mapPinnedLayers,
        mapSections = p[MAP_SECTIONS] ?: UiPrefs().mapSections,
        mapActiveStyle = p[MAP_ACTIVE_STYLE] ?: UiPrefs().mapActiveStyle,
        mapUserStyles = p[MAP_USER_STYLES] ?: UiPrefs().mapUserStyles,
        mapLegendOpen = p[MAP_LEGEND_OPEN] ?: UiPrefs().mapLegendOpen,
        mapShowHistoric = p[MAP_HISTORIC] ?: UiPrefs().mapShowHistoric,
        mapHistoricEpoch = p[MAP_HISTORIC_EPOCH] ?: UiPrefs().mapHistoricEpoch,
        mapHistoricOpacity = p[MAP_HISTORIC_OPACITY] ?: UiPrefs().mapHistoricOpacity,
        mapHistoricRoads = p[MAP_HISTORIC_ROADS] ?: UiPrefs().mapHistoricRoads,
        map3dEnabled = p[MAP_3D_ENABLED] ?: UiPrefs().map3dEnabled,
        map3dExaggeration = p[MAP_3D_EXAGGERATION] ?: UiPrefs().map3dExaggeration,
        carBinDistanceM = p[CAR_BIN] ?: UiPrefs().carBinDistanceM,
        carTooFastKmh = p[CAR_TOO_FAST] ?: UiPrefs().carTooFastKmh,
        carVoiceCues = p[CAR_VOICE] ?: UiPrefs().carVoiceCues,
        carSuggestEnter = p[CAR_SUGGEST] ?: UiPrefs().carSuggestEnter,
        carPassenger = p[CAR_PASSENGER] ?: UiPrefs().carPassenger,
        carSuggestNever = p[CAR_NEVER] ?: UiPrefs().carSuggestNever,
        carSuggestDismissals = p[CAR_DISMISSALS] ?: UiPrefs().carSuggestDismissals,
        carTheme = CarTheme.fromKey(p[CAR_THEME])
            // Before carTheme: "Always dark" on = dark, off = followed the system.
            ?: p[CAR_ALWAYS_DARK]?.let { if (it) CarTheme.DARK else CarTheme.AUTO }
            ?: UiPrefs().carTheme,
    )

    companion object {
        const val FILE_NAME = "fieldtick_ui"
        private val ONBOARDING = booleanPreferencesKey("onboardingDone")
        private val SAFETY = booleanPreferencesKey("safetyAccepted")
        private val TTS_ENGINE = stringPreferencesKey("ttsEngine")
        private val DEVELOPER = booleanPreferencesKey("developerMode")
        private val EXPERIMENTAL_DETECTORS = booleanPreferencesKey("experimentalDetectors")
        private val SIMULATOR = booleanPreferencesKey("simulatorEnabled")
        private val SIMULATOR_HOTSPOTS = booleanPreferencesKey("simulatorHotspots")
        private val RAW_CAPTURE = booleanPreferencesKey("rawCapture")
        private val CHART_RANGE = stringPreferencesKey("chartRange")
        private val CHART_LOG = booleanPreferencesKey("chartLog")
        private val CRASH_PROMPT = booleanPreferencesKey("crashPrompt")
        private val APP_STARTS = intPreferencesKey("appStarts")
        private val FEEDBACK_TIP_DISMISSED = booleanPreferencesKey("feedbackTipDismissed")
        private val HEAT_ENABLED = booleanPreferencesKey("heatHistoryEnabled")
        private val HEAT_STAT = stringPreferencesKey("heatHistoryStat")
        private val HEAT_OPACITY = floatPreferencesKey("heatHistoryOpacity")
        private val HEAT_RANGE = intPreferencesKey("heatHistoryRangeDays")
        private val HEAT_DEVICE = stringPreferencesKey("heatHistoryDevice")
        private val HEAT_SESSIONS = stringPreferencesKey("heatHistorySessions")
        private val COV_ENABLED = booleanPreferencesKey("coverageEnabled")
        private val COV_SCOPE = stringPreferencesKey("coverageScope")
        private val COV_FOOTPRINT = floatPreferencesKey("coverageFootprintM")
        private val SWEEP_SPACING = floatPreferencesKey("sweepSpacingM")
        private val SWEEP_AUDIO = booleanPreferencesKey("sweepAudioCues")
        private val NAV_VOICE = booleanPreferencesKey("navVoiceGuidance")
        private val MAP_ONLINE_SEARCH = booleanPreferencesKey("mapOnlineSearch")
        private val CS_TARGET = floatPreferencesKey("checkSourceTargetPercent")
        private val CS_MAX_MIN = intPreferencesKey("checkSourceMaxMinutes")
        private val CS_REF_RUNS = intPreferencesKey("checkSourceReferenceRuns")
        private val CS_DRIFT_PCT = intPreferencesKey("checkSourceDriftPercent")
        private val CS_DRIFT_SIGMA = floatPreferencesKey("checkSourceDriftSigma")
        private val CS_REMINDER = booleanPreferencesKey("checkSourceReminder")
        private val CS_REMINDER_DAYS = intPreferencesKey("checkSourceReminderDays")
        private val CS_REMINDER_LAST = longPreferencesKey("checkSourceReminderLast")
        private val G_NAME = stringPreferencesKey("group.displayName")
        private val G_COLOUR = intPreferencesKey("group.colour")
        private val G_AUTO_FINDS = booleanPreferencesKey("group.autoShareFinds")
        private val G_SHARE_ALARMS = booleanPreferencesKey("group.shareAlarms")
        private val G_NOTIFY_ALARMS = booleanPreferencesKey("group.notifyMemberAlarms")
        private val G_MIRROR = booleanPreferencesKey("group.mirrorToWatch")
        private val G_NEARBY = booleanPreferencesKey("group.transportNearby")
        private val G_LAN = booleanPreferencesKey("group.transportLan")
        private val G_PUBLIC = booleanPreferencesKey("group.allowPublicSharing")
        private val G_THUMBS = booleanPreferencesKey("group.fetchThumbnails")
        private val LABEL_FIELDS = intPreferencesKey("labelFieldsMask")
        private val MAP_TRACK = booleanPreferencesKey("mapShowTrack")
        private val MAP_HEAT = booleanPreferencesKey("mapShowHeat")
        private val MAP_FINDS = booleanPreferencesKey("mapShowFinds")
        private val MAP_CUSTOM = booleanPreferencesKey("mapShowCustom")
        private val MAP_LIDAR = booleanPreferencesKey("mapShowLidar")
        private val MAP_TERRAIN = booleanPreferencesKey("mapShowTerrain")
        private val MAP_TOURIST = booleanPreferencesKey("mapShowTourist")
        private val MAP_LIDAR_OPACITY = floatPreferencesKey("mapLidarOpacity")
        private val MAP_GEOLOGY = booleanPreferencesKey("mapShowGeology")
        private val MAP_GEOLOGY_OPACITY = floatPreferencesKey("mapGeologyOpacity")
        private val MAP_PROTECTED_AREAS = booleanPreferencesKey("mapShowProtectedAreas")
        private val MAP_CADASTRE = booleanPreferencesKey("mapShowCadastre")
        private val MAP_CONTOURS = booleanPreferencesKey("mapShowContours")
        private val MAP_QUICK_CHIPS = booleanPreferencesKey("mapQuickChips")
        private val MAP_PINNED = stringPreferencesKey("mapPinnedLayers")
        private val MAP_SECTIONS = stringPreferencesKey("mapSections")
        private val MAP_ACTIVE_STYLE = stringPreferencesKey("mapActiveStyle")
        private val MAP_USER_STYLES = stringPreferencesKey("mapUserStyles")
        private val MAP_LEGEND_OPEN = booleanPreferencesKey("mapLegendOpen")
        private val MAP_HISTORIC = booleanPreferencesKey("mapShowHistoric")
        private val MAP_HISTORIC_EPOCH = stringPreferencesKey("mapHistoricEpoch")
        private val MAP_HISTORIC_OPACITY = floatPreferencesKey("mapHistoricOpacity")
        private val MAP_HISTORIC_ROADS = booleanPreferencesKey("mapHistoricRoads")
        private val MAP_3D_ENABLED = booleanPreferencesKey("map3dEnabled")
        private val MAP_3D_EXAGGERATION = floatPreferencesKey("map3dExaggeration")
        private val CAR_BIN = intPreferencesKey("carBinDistanceM")
        private val CAR_TOO_FAST = intPreferencesKey("carTooFastKmh")
        private val CAR_VOICE = booleanPreferencesKey("carVoiceCues")
        private val CAR_SUGGEST = booleanPreferencesKey("carSuggestEnter")
        private val CAR_PASSENGER = booleanPreferencesKey("carPassenger")
        private val CAR_NEVER = booleanPreferencesKey("carSuggestNever")
        private val CAR_DISMISSALS = stringPreferencesKey("carSuggestDismissals")
        /** Legacy (until carTheme): only read to migrate, then removed. */
        private val CAR_ALWAYS_DARK = booleanPreferencesKey("carAlwaysDark")
        private val CAR_THEME = stringPreferencesKey("carTheme")

        private val singleton = DataStoreSingleton { context, scope -> create(context, scope) }

        /** The process-wide store (a DataStore file must have exactly one instance per process). */
        fun get(context: Context): UiPrefsStore = singleton.get(context)

        /** A separate store (tests: give each a unique [fileName]). */
        fun create(context: Context, scope: CoroutineScope, fileName: String = FILE_NAME): UiPrefsStore =
            UiPrefsStore(PrefsDataStores.create(context, scope, fileName))
    }
}

/** The heat-map choices of the Map tab as the pure model the map module uses. */
fun UiPrefs.heatHistory(): app.fieldtick.map.HeatHistoryPrefs = app.fieldtick.map.HeatHistoryPrefs(
    enabled = heatHistoryEnabled,
    stat = runCatching { app.fieldtick.map.HeatStat.valueOf(heatHistoryStat) }.getOrDefault(app.fieldtick.map.HeatStat.MAX),
    opacity = heatHistoryOpacity.coerceIn(app.fieldtick.map.HeatHistoryPrefs.MIN_OPACITY, 1f),
    rangeDays = heatHistoryRangeDays.coerceAtLeast(0),
    deviceKey = heatHistoryDevice?.takeIf { it.isNotBlank() },
    sessionIds = heatHistorySessions.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }.toSet(),
)

fun UiPrefs.withHeatHistory(h: app.fieldtick.map.HeatHistoryPrefs): UiPrefs = copy(
    heatHistoryEnabled = h.enabled,
    heatHistoryStat = h.stat.name,
    heatHistoryOpacity = h.opacity,
    heatHistoryRangeDays = h.rangeDays,
    heatHistoryDevice = h.deviceKey,
    heatHistorySessions = h.sessionIds.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(","),
)
