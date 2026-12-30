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
    /** "Trip · Author" of the shared trip file this session came from; null for the user's own sessions. */
    val originLabel: String? = null,
    /** Group outing (hex) this walk was shared in, and its chip; null for solo walks. */
    val groupOutingId: String? = null,
    val group: GroupChipUi? = null,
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
    /** Indicative spectrum hint (`SourceHint` name) and its `HintConfidence` name, for the main-chain line of a label. */
    val isotopeHint: String? = null,
    val hintConfidence: String? = null,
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
    /** Not public (Private or Group); see [visibility]. */
    val isPrivate: Boolean,
    /** The Group level: not public, but shared with my group during outings. */
    val shareWithGroup: Boolean = false,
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
    /** "Trip · Author" of the shared trip file this find came from; null for the user's own finds. */
    val originLabel: String? = null,
) {
    val hasLocation: Boolean
        get() = lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    val coverPhoto: PhotoRef? get() = photos.firstOrNull()

    /** Private / Group / Public. */
    val visibility: app.fieldtick.data.db.FindVisibility
        get() = when {
            !isPrivate -> app.fieldtick.data.db.FindVisibility.PUBLIC
            shareWithGroup -> app.fieldtick.data.db.FindVisibility.GROUP
            else -> app.fieldtick.data.db.FindVisibility.PRIVATE
        }

    /**
     * False for a find "placed on map" away from the user (stored without a reading as 0/0; a real detector
     * never reads 0 cps): screens show "—" instead of 0 µSv/h.
     */
    val hasReading: Boolean get() = peakDoseRate > 0.0 || peakCps > 0.0 || rock != null

    /**
     * The find's own peak dose rate. A linked rock measurement is shown separately in the rock-measurement
     * group; it must not replace the peak reading captured when the find was marked.
     */
    val headlineDoseRate: Double get() = peakDoseRate

    /** × background matching [headlineDoseRate], captured with the find's peak reading. */
    val headlineRatio: Double? get() = ratio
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
    /** A bulk Group / Public change would send finds from before the running group outing: asks first (null = nothing to ask). */
    val bulkShare: BulkSharePrompt? = null,
)

/** "[olderCount] finds from before this outing will be shared with the group, with exact positions" (of [total] selected). */
@Immutable
data class BulkSharePrompt(val olderCount: Int, val total: Int)

/** Answers to [BulkSharePrompt]. */
enum class BulkShareChoice {
    /** Share every selected find with the outing. */
    SHARE_ALL,

    /** Change the level of every selected find, but send only the ones made during the outing. */
    ONLY_NEW,

    /** Change nothing. */
    CANCEL,
}

/** Kinds of timeline entries in a session. */
enum class TimelineKind {
    ALARM, ALARM_CLEARED, HOTSPOT, BACKGROUND, FIND, CONNECTED, DISCONNECTED, NOTE, RECOVERED, RESUMED, ROCK,
    /** An event the detector itself reported (alarm, power, charge…); [TimelineEvent.detail] holds its stable name, shown through [DeviceEventLabels]. */
    DEVICE_EVENT,
    /** The user acknowledged the alarms. */
    ACK,
    /** A car survey started. */
    DRIVE,
    /** A "to revisit" pin dropped while driving. */
    REVISIT,
    /** The session was imported from a file or trip. */
    IMPORTED,
    /** The peak locator's estimate after a hotspot ([TimelineEvent.peak] has the position). */
    PEAK,
    /** Bookkeeping that is not shown on the timeline (the detector's dose counter). */
    HIDDEN,
    OTHER,
}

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
    /** [TimelineKind.PEAK]: the estimated position and its radius. */
    val peak: PeakPoint? = null,
)

/** The estimated peak of a hotspot: position and the radius it most probably lies within, m. */
@Immutable
data class PeakPoint(val lat: Double, val lon: Double, val radiusM: Double)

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
    /** "Trip · Author" of the shared trip file this session came from; null for the user's own sessions. */
    val originLabel: String? = null,
    /** Group outing (hex) this walk was shared in; null for solo walks. */
    val groupOutingId: String? = null,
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
    /** Safecast bGeigie Nano log, uploaded by the user at safecast.org. */
    LOG("LOG", "text/plain"),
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
    /** First and last recorded position of the track (for "Share start / end"); null without GPS. */
    val startLat: Double? = null,
    val startLon: Double? = null,
    val endLat: Double? = null,
    val endLon: Double? = null,
    /** Format currently being written, for a progress indicator. */
    val exporting: SessionExportFormat? = null,
    val loading: Boolean = false,
    val display: SessionsDisplay = SessionsDisplay(),
    /** Elevation + dose profile of the track; null when the session has no (usable) altitude, which hides the card. */
    val profile: ElevationProfileUi? = null,
    /** Set for a session of a group outing with other members: who a share includes. */
    val groupShare: GroupShareUi? = null,
    /** The people, tracks and finds of the group outing this walk belongs to; null for solo walks. */
    val group: GroupOutingRecordUi? = null,
    /** Time index of the user's own GPS track for the timeline playback (the scrubber never follows a friend); null without GPS. */
    val playbackTrack: app.fieldtick.sessions.playback.PlaybackTrack? = null,
    /** The spectrum along the walk (slices of the detector's spectrum); null when the walk has none. */
    val spectra: app.fieldtick.sessions.spectra.SessionSpectraUi? = null,
)

/**
 * The elevation profile plus the colour of each of its points (the map's dose-band colour of the point's dose rate,
 * ARGB, same length as `profile.points`; computed where the map's colour scale lives).
 */
@Immutable
data class ElevationProfileUi(
    val profile: app.fieldtick.model.profile.TrackProfile,
    val colorsArgb: List<Int>,
    /** Colour of the peak marker: the band of the real maximum (the line colours follow the per-point mean). Null = the point's colour. */
    val peakColorArgb: Int? = null,
)

/** Spectrum attached to a find, with an (indicative) isotope hint. */
@Immutable
data class SpectrumHint(
    val spectrumId: Long,
    /** e.g. "Uranium series (Bi-214 609 keV)". */
    val hint: String?,
    val realTimeS: Double,
    /** The main radiation chain of the spectrum (isotope analysis, indicative), null when none is identified. */
    val chain: app.fieldtick.signal.spectrum.MainChain? = null,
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
    /** Voice notes block; null hides it (hosts without voice notes, previews). */
    val voice: VoiceUiState? = null,
    /** Set for a find kept from a friend of a group outing: public sharing needs that friend's consent. */
    val groupShare: FindGroupShareUi? = null,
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
    /** Which view of the Rocks tab is showing. */
    val view: RocksView = RocksView.RANKING,
    /** The photo catalogue (all rocks, unfiltered, plus its controls). */
    val catalogue: CatalogueUiState = CatalogueUiState(),
)

/** Blur choices offered in the UI, metres (the same list as Settings; `0` = exact, confirmed per share). */
val BlurChoices: List<Int> = app.fieldtick.model.SharingConfig.BLUR_CHOICES
