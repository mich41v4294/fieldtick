package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.TransportKind
import app.fieldtick.signal.ComparableScore

/*
 * Immutable UI models for the sessions/finds screens. The integration layer maps Room entities
 * into these with [app.fieldtick.sessions.model.SessionsMapper] (or builds them itself); the
 * screens never touch the database.
 *
 * Units: dose rate µSv/h, dose µSv, count rate cps, distances metres, times epoch-ms UTC.
 */

/** A photo the screens can show; [path] is an absolute file path or a `content://` URI string. */
@Immutable
data class PhotoRef(val path: String) {
    /** File name part (what `Find.photoPaths` stores). */
    val name: String get() = path.substringAfterLast('/')
}

/** User display preferences the screens honour (from `AppSettings`). */
@Immutable
data class SessionsDisplay(
    val doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    val hero: HeroValue = HeroValue.DOSE_RATE,
    /** Ladder for level colours/badges (same as the live alarms). */
    val alarms: AlarmConfig = AlarmConfig(),
    /** Sharing blur default, metres (0 = exact). */
    val defaultBlurMeters: Int = 0,
    /** Observer name for share cards ("measured by …"); blank = none. */
    val observerName: String = "",
)

/** One row of the sessions list. */
@Immutable
data class SessionListItem(
    val id: Long,
    /** User-given name; blank → the list shows a date-based fallback. */
    val name: String,
    val note: String = "",
    val startWallMs: Long,
    /** Null while recording. */
    val endWallMs: Long?,
    /** Short model, e.g. `RC-110` (or blank when unknown). */
    val deviceModel: String,
    val deviceSerial: String = "",
    val maxDoseRate: Double,
    val maxCps: Double = 0.0,
    val backgroundMicroSvH: Double? = null,
    val sessionDoseMicroSv: Double,
    val distanceM: Double,
    val findCount: Int,
    val eventCount: Int = 0,
    val sampleCount: Int = 0,
    val isPrivate: Boolean,
    /** Severity of [maxDoseRate] on the user's ladder. */
    val level: AlarmLevel,
) {
    val isActive: Boolean get() = endWallMs == null
    val durationMs: Long? get() = endWallMs?.let { (it - startWallMs).coerceAtLeast(0) }

    /** Max relative to background, when one was captured. */
    val maxRatio: Double? get() = backgroundMicroSvH?.takeIf { it > 0 && maxDoseRate.isFinite() }?.let { maxDoseRate / it }
}

/** Quick filters above the sessions list. */
enum class SessionFilter { ALL, WITH_FINDS, ELEVATED, SHARED }

/** State of [app.fieldtick.sessions.ui.SessionsScreen]. */
@Immutable
data class SessionsUiState(
    val items: List<SessionListItem> = emptyList(),
    val loading: Boolean = false,
    val query: String = "",
    val filter: SessionFilter = SessionFilter.ALL,
    val display: SessionsDisplay = SessionsDisplay(),
)

/** Rock (stationary sample) measurement as shown on find cards/leaderboards. */
@Immutable
data class RockUi(
    val id: Long,
    val findId: Long?,
    val wallMs: Long,
    val durationS: Double,
    /** Net (rock − background) dose rate at contact, µSv/h, device-normalised. */
    val netMicroSvH: Double,
    val netMicroSvHSigma: Double,
    val grossCps: Double,
    val netCps: Double,
    val netCpsSigma: Double,
    val backgroundCps: Double,
    val ratio: Double?,
    val ratioSigma: Double?,
    val contactMicroSvH: Double,
    val deviceModel: String,
    val deviceSerial: String,
    val cpsPerMicroSvH: Double,
    val settled: Boolean,
    val score: Double,
    /** Linked find name (for the ranking screen), if any. */
    val findName: String? = null,
    val findPhoto: PhotoRef? = null,
    /**
     * A background was known when the rock was measured (stored `RockMeasurement.backgroundKnown`), so the net
     * values and [ratio] are background-subtracted. Defaults to `backgroundCps > 0` for hand-built values.
     */
    val backgroundKnown: Boolean = backgroundCps > 0,
    /** Standard rock protocol version (null = quick measurement) and its compliance (schema v3). */
    val protocolVersion: Int? = null,
    val compliant: Boolean = false,
    /** `RockGeometry` name (SPECIMEN / OUTCROP) of a standard measurement. */
    val geometry: String? = null,
) {
    val significance: Double get() = if (netCpsSigma > 0) netCps / netCpsSigma else 0.0
    val comparable: ComparableScore get() = ComparableScore(netMicroSvH, netMicroSvHSigma, ratio, ratioSigma)
}

/** One find (card in the leaderboard, header of the detail screen). */
@Immutable
data class FindItem(
    val id: Long,
    val uuid: String = "",
    val name: String,
    val note: String = "",
    val wallMs: Long,
    val lat: Double?,
    val lon: Double?,
    val accuracyM: Float? = null,
    val altitudeM: Double? = null,
    val peakDoseRate: Double,
    val peakCps: Double,
    val ratio: Double?,
    val photos: List<PhotoRef> = emptyList(),
    val rock: RockUi? = null,
    val isPrivate: Boolean,
    val sharedAt: Long? = null,
    /** Detector short model, e.g. `RC-110` (from the rock measurement or the session). */
    val deviceModel: String = "",
    val deviceSerial: String = "",
    /** Detector firmware of the session the find belongs to (e.g. `4.15`); blank = unknown. */
    val deviceFirmware: String = "",
    /** Who measured it: null/blank = me, otherwise a friend's name (imported finds). */
    val observer: String? = null,
    val sessionId: Long? = null,
    val sessionName: String? = null,
    val spectrumId: Long? = null,
    val level: AlarmLevel = AlarmLevel.NONE,
    /** Transport link used when the find was recorded (null when unknown). */
    val transport: TransportKind? = null,
) {
    val hasLocation: Boolean
        get() = lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    val coverPhoto: PhotoRef? get() = photos.firstOrNull()

    /**
     * False for a find "placed on map" away from the user (stored without a reading as 0/0; a real detector
     * never reads 0 cps): screens show "—" instead of 0 µSv/h.
     */
    val hasReading: Boolean get() = peakDoseRate > 0.0 || peakCps > 0.0 || rock != null

    /**
     * The headline dose rate: with a rock measurement linked, its result (net at contact, or the contact reading
     * when no background was known) rather than the peak seen while it was measured; else the peak. A rock at
     * background has a net of 0 ± noise: never shown below 0.
     */
    val headlineDoseRate: Double
        get() = rock?.let { if (it.backgroundKnown) it.netMicroSvH.coerceAtLeast(0.0) else it.contactMicroSvH } ?: peakDoseRate

    /** × background matching [headlineDoseRate] (the rock's ratio when a rock is linked). */
    val headlineRatio: Double? get() = if (rock != null) rock.ratio else ratio
}

/** Leaderboard orderings (mirrors `FindSort` in :core:data). */
enum class FindOrder { NEWEST, PEAK_DOSE, RATIO, SCORE }

/** State of [app.fieldtick.sessions.ui.FindsScreen]. */
@Immutable
data class FindsUiState(
    val finds: List<FindItem> = emptyList(),
    val order: FindOrder = FindOrder.NEWEST,
    val loading: Boolean = false,
    val display: SessionsDisplay = SessionsDisplay(),
)

/** Kinds of timeline entries in a session. */
enum class TimelineKind { ALARM, ALARM_CLEARED, HOTSPOT, BACKGROUND, FIND, CONNECTED, DISCONNECTED, NOTE, RECOVERED, RESUMED, ROCK, OTHER }

/** One event of the session timeline. */
@Immutable
data class TimelineEvent(
    val id: Long,
    val wallMs: Long,
    val kind: TimelineKind,
    val level: AlarmLevel,
    /** Optional detail from the payload (message, value…). */
    val detail: String? = null,
    /** Value (µSv/h) attached to the event, if any. */
    val doseRate: Double? = null,
    /** Find opened when the event is tapped. */
    val findId: Long? = null,
)

/** Everything in the session header. */
@Immutable
data class SessionHeader(
    val id: Long,
    val name: String,
    val note: String,
    val startWallMs: Long,
    val endWallMs: Long?,
    val deviceModel: String,
    val deviceSerial: String,
    val firmware: String,
    val backgroundMicroSvH: Double?,
    val backgroundCps: Double?,
    val maxDoseRate: Double,
    val maxCps: Double,
    val sessionDoseMicroSv: Double,
    val distanceM: Double,
    val sampleCount: Int,
    val isPrivate: Boolean,
    val level: AlarmLevel,
    /** Transport link used for the session (null when unknown). */
    val transport: TransportKind? = null,
) {
    val isActive: Boolean get() = endWallMs == null
    val maxRatio: Double? get() = backgroundMicroSvH?.takeIf { it > 0 }?.let { maxDoseRate / it }
}

/** Export formats offered for a whole session. */
enum class SessionExportFormat(val extension: String, val mime: String) {
    RCTRK("rctrk", "text/tab-separated-values"),
    CSV("csv", "text/csv"),
    GPX("gpx", "application/gpx+xml"),
    KML("kml", "application/vnd.google-earth.kml+xml"),
    GEOJSON("geojson", "application/geo+json"),
}

/** Export formats offered for a single find. */
enum class FindExportFormat(val extension: String, val mime: String) {
    GPX("gpx", "application/gpx+xml"),
    KML("kml", "application/vnd.google-earth.kml+xml"),
}

/** What to do with an exported file. */
enum class ExportTarget { SHARE, SAVE }

/** State of [app.fieldtick.sessions.ui.SessionDetailScreen]. */
@Immutable
data class SessionDetailUiState(
    val header: SessionHeader? = null,
    /** Downsampled dose-rate envelope (from `SessionRepository.observeChart`). */
    val chart: List<ChartPoint> = emptyList(),
    val finds: List<FindItem> = emptyList(),
    val events: List<TimelineEvent> = emptyList(),
    /** Whether any sample has GPS (map slot shown, GPX/KML/GeoJSON/.rctrk meaningful). */
    val hasTrack: Boolean = true,
    /** Where to centre the Žhavá místa map (e.g. the hottest point); null = no position. */
    val hottestLat: Double? = null,
    val hottestLon: Double? = null,
    /** Format currently being written, for a progress indicator. */
    val exporting: SessionExportFormat? = null,
    val loading: Boolean = false,
    val display: SessionsDisplay = SessionsDisplay(),
)

/** Spectrum attached to a find, with an (indicative) isotope hint. */
@Immutable
data class SpectrumHint(
    val spectrumId: Long,
    /** e.g. "Uranium series (Bi-214 609 keV)". */
    val hint: String?,
    val realTimeS: Double,
)

/** State of [app.fieldtick.sessions.ui.FindDetailScreen]. */
@Immutable
data class FindDetailUiState(
    val find: FindItem? = null,
    /** Older measurements of the same rock, newest first (the primary one is [FindItem.rock]). */
    val otherRocks: List<RockUi> = emptyList(),
    val spectrum: SpectrumHint? = null,
    /** Blur applied to coordinates whenever this find is shared (0/100/500/1000 m). */
    val blurMeters: Int = 0,
    /** Optional place name for the card ("Jáchymov, Svornost dump"). */
    val placeName: String? = null,
    val loading: Boolean = false,
    val display: SessionsDisplay = SessionsDisplay(),
)

/** Ranking orderings for rock measurements (mirrors `RockSort`). */
enum class RockOrder { SCORE, CONTACT_DOSE, RATIO, NEWEST }

/** State of [app.fieldtick.sessions.ui.RockRankingScreen]. */
@Immutable
data class RockRankingUiState(
    val rocks: List<RockUi> = emptyList(),
    val order: RockOrder = RockOrder.SCORE,
    val onlySettled: Boolean = false,
    /** Rank only standard-protocol (compliant) measurements — the fair comparison; on by default. */
    val onlyStandard: Boolean = true,
    val loading: Boolean = false,
    val display: SessionsDisplay = SessionsDisplay(),
)

/** Blur choices offered in the UI, metres (the same list as Settings; `0` = exact, confirmed per share). */
val BlurChoices: List<Int> = app.fieldtick.model.SharingConfig.BLUR_CHOICES
