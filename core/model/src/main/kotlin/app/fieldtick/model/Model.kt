package app.fieldtick.model

/**
 * Shared domain types. Pure Kotlin, no Android. Every module agrees on these.
 * Times: `elapsedMs` = monotonic (SystemClock.elapsedRealtime) for maths/ageing,
 * `wallMs` = epoch millis UTC for display/recording/export.
 */

/** One live reading from the detector (RealTimeData), as received by the phone. */
data class Sample(
    val elapsedMs: Long,
    val wallMs: Long,
    /** Device-filtered count rate, counts per second. */
    val cps: Double,
    /** Relative 1σ error of [cps] reported by the device, percent. */
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    val doseRateErrPct: Double,
)

/** A GPS fix. */
data class GeoFix(
    val wallMs: Long,
    val elapsedMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val altitudeM: Double? = null,
    val speedMps: Float? = null,
    val bearingDeg: Float? = null,
)

enum class LinkState { DISCONNECTED, SCANNING, CONNECTING, CONNECTED, RECONNECTING, NO_DATA }

/** High-level detector transport family, shown as a badge in session headers and share cards. */
enum class TransportKind {
    BLE,
    USB,
    SPP,
    LAN,
    AUDIO,
    SIMULATOR;

    /** Short compact badge label suitable for pills and share cards. */
    val badge: String
        get() = when (this) {
            BLE -> "BLE"
            USB -> "USB"
            SPP -> "SPP"
            LAN -> "LAN"
            AUDIO -> "Audio"
            SIMULATOR -> "SIM"
        }
}

/** Overall alarm severity, ordered from least to most urgent. */
enum class AlarmLevel { NONE, NOTICE, WARNING, DANGER, CONNECTION_LOST }

enum class Trend { FALLING, STEADY, RISING }

enum class SoundMode {
    OFF,
    /** One tick per count (auto-divided at high rates). */
    GEIGER,
    /** Variometer: beep rate/pitch follow σ above background. */
    VARIO,
    /** Silent until a significant anomaly, then a rising chirp. */
    ANOMALY_ONLY,
    /** Soft ticks plus a pitch accent on anomalies (default). */
    MIXED,
}

/** [label] is display text (upright Greek mu U+03BC, see [DoseFormat]); nothing stores or exports it. */
enum class DoseRateUnit(val label: String, private val perMicroSvH: Double) {
    MICRO_SV_H("\u03BCSv/h", 1.0),
    NANO_SV_H("nSv/h", 1000.0),
    MICRO_R_H("\u03BCR/h", 100.0);

    /** Plain-text label for files and shared text: keeps the micro sign U+00B5 that exports always used. */
    val exportLabel: String get() = label.replace('\u03BC', '\u00B5')

    fun fromMicroSvH(v: Double): Double = v * perMicroSvH
}

enum class HeroValue { DOSE_RATE, CPS }

/** Detector model characteristics relevant to statistics/thresholds. */
data class DetectorProfile(
    val model: String,
    val serial: String,
    /** Cs-137 sensitivity, cps per µSv/h (RC-110 ≈ 77, RC-103 ≈ 30, RC-103G ≈ 40). */
    val cpsPerMicroSvH: Double,
)

// ---------------------------------------------------------------------------------------------
// Settings (persisted by :core:data, consumed everywhere). All fields have safe defaults.
// ---------------------------------------------------------------------------------------------

data class AlarmConfig(
    /** Absolute dose-rate safety ladder, µSv/h: NOTICE, WARNING, DANGER. */
    val doseRateNotice: Double = 1.0,
    val doseRateWarning: Double = 10.0,
    val doseRateDanger: Double = 100.0,
    val relativeEnabled: Boolean = true,
    /** × background for an "interesting" find (NOTICE) and a "hot" find (WARNING). */
    val relativeInteresting: Double = 3.0,
    val relativeHot: Double = 10.0,
    val hotspotEnabled: Boolean = true,
    /** Significance threshold for the hotspot detector, in σ above background. */
    val hotspotSigma: Double = 4.0,
    val sessionDoseEnabled: Boolean = true,
    val sessionDoseMicroSv: Double = 10.0,
    val noDataWarnMs: Long = 5_000,
    val noDataAlarmMs: Long = 15_000,
    /**
     * Phone sound, vibration, voice and heads-up alerts for a silent detector link (no-data WARNING and
     * CONNECTION_LOST). Off = the link state is still shown (Live banner, notification) but the phone does not alert;
     * dose alarms cannot sound while the link is down either.
     */
    val connectionAlertsEnabled: Boolean = true,
    /** Same for the watch: vibration, full-screen alarm card and its speaker. Independent of the phone switch. */
    val connectionAlertsOnWatch: Boolean = true,
    /** Repeat an unacknowledged connection-lost alert this often; 0 = never. */
    val connectionReAlertMs: Long = 30_000,
    /** Say / play "connection restored" when readings return after a connection alert. */
    val announceReconnect: Boolean = true,
    val detectorBatteryWarnPct: Int = 20,
    val detectorBatteryCriticalPct: Int = 10,
    val phoneBatteryWarnPct: Int = 20,
    val phoneBatteryCriticalPct: Int = 10,
    /** Also write dose-rate thresholds to the detector as a backup alarm (clicks off, alarm beep/vibration on). */
    val writeDeviceAlarms: Boolean = true,
    /** Master switch: the peak locator exists at all (Live chip, card, pinpoint, estimates). Off hides it and turns it off. */
    val peakLocatorAvailable: Boolean = true,
    /** After a hotspot, estimate where the peak was (card, map pin, pinpoint mode). */
    val peakLocatorEnabled: Boolean = true,
    /** Say the estimate in the earbuds (respects mute). */
    val peakLocatorSpeak: Boolean = true,
)

enum class AnnounceItem { DOSE_RATE, CPS, BACKGROUND_RATIO, TREND, SESSION_DOSE }

data class AudioConfig(
    val soundMode: SoundMode = SoundMode.MIXED,
    /** 0..1 relative volume of ticks/tones. */
    val volume: Float = 0.7f,
    val announceEnabled: Boolean = true,
    val announceIntervalS: Int = 60,
    /** Only announce periodically if the value changed by more than this since the last announcement. */
    val announceMinChangePct: Int = 20,
    val announceItems: Set<AnnounceItem> = setOf(AnnounceItem.DOSE_RATE, AnnounceItem.BACKGROUND_RATIO, AnnounceItem.TREND),
    /** Earbud play/pause tap announces the reading. */
    val headsetButtonAnnounces: Boolean = true,
    /** Alarms additionally on the phone speaker at alarm volume. */
    val alarmsOnPhoneSpeaker: Boolean = false,
    /** BCP-47 tag, null = phone default. */
    val ttsLanguageTag: String? = null,
    val speechRate: Float = 1.0f,
    /** Active quick sound profile (id of [SoundProfileIds]); an overlay on the settings above, see [SoundProfiles.effective]. */
    val soundProfile: String = SoundProfileIds.TICKS_VOICE,
    /** The profiles' edits (components, names, order, hidden) in [SoundProfiles.encode] form; empty = the defaults. */
    val soundProfiles: String = "",
)

/** App-wide light/dark appearance. [AppearanceMode.AUTO] follows the system; sunlight mode overrides either explicit choice. */
enum class AppearanceMode { AUTO, LIGHT, DARK }

/**
 * Which value the Live hero (and its ±) shows. [SMOOTHED]: the app's adaptive average over up to 10 s, with an error that
 * matches that window. [DETECTOR]: the detector's own per-record value, like its display, with the detector's error
 * (Poisson over the 1 s window when it reports none). Recordings and exports always keep the raw values.
 */
enum class ValueDisplay { SMOOTHED, DETECTOR }

data class DisplayConfig(
    val hero: HeroValue = HeroValue.DOSE_RATE,
    val doseRateUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    val sunlightMode: Boolean = false,
    val gloveMode: Boolean = false,
    val keepScreenOn: Boolean = false,
    val dynamicColor: Boolean = true,
    /** Explicit appearance override; AUTO preserves the system-following behaviour for existing users. */
    val appearance: AppearanceMode = AppearanceMode.AUTO,
    /**
     * While a survey runs, going home shrinks the app into a picture-in-picture window with the live reading (like a
     * video player). The system's own per-app picture-in-picture switch still wins.
     */
    val pictureInPicture: Boolean = true,
    /** Smoothed (default) or the detector's raw per-record value in the Live hero; set in the Detector screen. */
    val valueDisplay: ValueDisplay = ValueDisplay.SMOOTHED,
)

data class WatchConfig(
    val hapticGeiger: Boolean = false,
    val relayHz: Int = 1,
    /** What the watch plays on its own speaker (or on earbuds paired to the watch). Mirrored to the watch. */
    val speaker: WatchSpeakerMode = WatchSpeakerMode.OFF,
    /**
     * Wall-clock time [speaker] was last changed on the phone (0 = never). The mode can also be changed on the
     * watch; the newer change wins (see `WatchSettingsMessage`).
     */
    val speakerChangedAtMs: Long = 0L,
)

/**
 * Optional audio on the watch's speaker. **Wire format = ordinal** (WatchSettingsMessage, WatchStatus): append
 * only, never reorder or remove.
 */
enum class WatchSpeakerMode {
    OFF,
    /** Alarm earcons and spoken alarms, plus the watch's own "phone silent" alarm. */
    ALARMS,
    /** Alarms plus spoken readings (periodic, on-change). */
    ALARMS_AND_READINGS,
    /** Alarms, readings and Geiger ticks. */
    EVERYTHING,
}

enum class MapStyle { OSM_STANDARD, TOPO, SATELLITE }

data class MapConfig(
    val style: MapStyle = MapStyle.TOPO,
    val heatCellMeters: Int = 4,
    val recordTrack: Boolean = true,
    /** While a session records, save the detector's spectrum every [spectraIntervalS] seconds (detectors with spectra only). */
    val spectraAlongWalk: Boolean = true,
    val spectraIntervalS: Int = DEFAULT_SPECTRA_INTERVAL_S,
) {
    companion object {
        const val DEFAULT_SPECTRA_INTERVAL_S: Int = 20
        const val MIN_SPECTRA_INTERVAL_S: Int = 10
        const val MAX_SPECTRA_INTERVAL_S: Int = 60
    }
}

data class SharingConfig(
    /** New finds/sessions are private unless explicitly shared. */
    val privateByDefault: Boolean = true,
    /**
     * Coordinates are snapped to a grid of this many metres when publishing. `0` = "exact", which every
     * publish path still clamps to [MIN_PUBLISH_BLUR_M] unless the user confirms the exact location each time
     * (see [publishBlur]).
     */
    val blurMeters: Int = DEFAULT_BLUR_M,
    val observerName: String = "",
    /** Explicitly allow finds already marked private to be published by the MQTT integration. */
    val sharePrivateFindsViaMqtt: Boolean = false,
    /**
     * "Hide the start and end of shared tracks": where the "Trim start and end" control of every share and export sheet
     * starts. Metres around the start and end point (`0` = off; see `TrimSpec` in `:core:export`). Off by default: an
     * export is often the user's own copy, and every sheet shows the control.
     */
    val trimStartEndMeters: Int = 0,
    /** The same in minutes from each end (`0` = off). */
    val trimStartEndMinutes: Int = 0,
) {
    companion object {
        /** Default blur: Žhavá místa asks not to publish small U/Th occurrences or mine workings precisely. */
        const val DEFAULT_BLUR_M: Int = 500

        /** Smallest blur any publish path uses without a per-share "Exact location" confirmation. */
        const val MIN_PUBLISH_BLUR_M: Int = 100

        /** The blur choices every selector offers (`0` = exact, confirmed per share). */
        val BLUR_CHOICES: List<Int> = listOf(0, 100, 500, 1_000, 5_000)

        /** The "Trim start and end" distance levels (metres around the start and end point, `0` = off). */
        val TRIM_METER_CHOICES: List<Int> = listOf(0, 100, 250, 500, 1_000)

        /** The "Trim start and end" time levels (minutes from each end, `0` = off). */
        val TRIM_MINUTE_CHOICES: List<Int> = listOf(0, 1, 5, 10)

        /**
         * The blur a publish path actually applies: [requested] clamped to at least [MIN_PUBLISH_BLUR_M], or
         * `0` only when the user chose "exact" **and** confirmed it for this share ([exactConfirmed]).
         */
        fun publishBlur(requested: Int, exactConfirmed: Boolean): Int =
            if (requested <= 0 && exactConfirmed) 0 else maxOf(requested, MIN_PUBLISH_BLUR_M)
    }
}

/**
 * Personal dose log options. Levels are µSv per period and 0 = not set. The reference background is the outdoor
 * natural-background gamma dose rate (µSv/h) the log compares totals with; the default is [DEFAULT_BACKGROUND_MICRO_SV_H].
 */
data class DoseLogConfig(
    /** First day counted, ISO `yyyy-MM-dd`; blank = all time. */
    val startDate: String = "",
    /** Count imported sessions and the ones merged from shared trips. */
    val includeImported: Boolean = false,
    val backgroundMicroSvH: Double = DEFAULT_BACKGROUND_MICRO_SV_H,
    val dayLevelMicroSv: Double = 0.0,
    val monthLevelMicroSv: Double = 0.0,
    val yearLevelMicroSv: Double = 0.0,
) {
    companion object {
        /** A round figure inside the 0.05-0.3 µSv/h range the Czech SÚJB gives for outdoor natural gamma background. */
        const val DEFAULT_BACKGROUND_MICRO_SV_H: Double = 0.10
    }
}

data class AppSettings(
    val alarm: AlarmConfig = AlarmConfig(),
    val audio: AudioConfig = AudioConfig(),
    val display: DisplayConfig = DisplayConfig(),
    val watch: WatchConfig = WatchConfig(),
    val map: MapConfig = MapConfig(),
    val sharing: SharingConfig = SharingConfig(),
    val doseLog: DoseLogConfig = DoseLogConfig(),
)
