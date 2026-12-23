package app.fieldtick.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.fieldtick.model.AlarmLevel
import java.util.UUID

/*
 * Room entities. Units: dose rate µSv/h, dose µSv, count rate cps, distance/accuracy metres,
 * times epoch-ms UTC (`wallMs`) or SystemClock.elapsedRealtime ms (`elapsedMs`).
 *
 * Foreign keys: samples/events CASCADE with their session; finds/rocks/spectra SET NULL on session
 * delete (finds outlive sessions). Find ↔ rock/spectrum links are plain indexed columns (no FK, to
 * avoid a reference cycle) and are maintained by the repositories.
 *
 * `uuid` columns are stable cross-device identifiers for backup merge / sharing with friends.
 */

/** One recording (a prospecting walk). Stats are maintained live by [app.fieldtick.data.SessionRecorder]. */
@Entity(
    tableName = "sessions",
    indices = [Index("startWallMs"), Index(value = ["uuid"], unique = true)],
)
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val startWallMs: Long,
    /** Null while recording (or after a crash until recovery runs). */
    val endWallMs: Long? = null,
    val deviceSerial: String = "",
    val deviceModel: String = "",
    val firmware: String = "",
    val name: String = "",
    val note: String = "",
    val backgroundCps: Double? = null,
    val backgroundMicroSvH: Double? = null,
    val backgroundCapturedAt: Long? = null,
    /** Maximum dose rate seen, µSv/h. */
    val maxDoseRate: Double = 0.0,
    /** Maximum count rate seen, cps. */
    val maxCps: Double = 0.0,
    /** Integrated dose over the session, µSv (trapezoidal, gaps > 10 s not integrated). */
    val sessionDoseMicroSv: Double = 0.0,
    /** Gated track length, metres. */
    val distanceM: Double = 0.0,
    val sampleCount: Int = 0,
    val isPrivate: Boolean = true,
    /** Detector driver id ("radiacode", "simulator", "scinticore", …). Schema v4; older rows are RadiaCode. */
    @ColumnInfo(defaultValue = DEFAULT_DRIVER)
    val deviceDriver: String = DEFAULT_DRIVER,
    /**
     * Per-device lookup key (the driver's storage key: the bare serial for RadiaCode and the simulator,
     * `"$driverId:$serial"` for other drivers). Schema v4; migrated rows get [deviceSerial]. Blank on insert means
     * "use [deviceSerial]" (the DAOs fill it, see [withDeviceKey]). [deviceSerial] stays the display/export value.
     */
    @ColumnInfo(defaultValue = "")
    val deviceKey: String = "",
    /** Detector firmware build identifier (alongside the application version in [firmware]); null when unknown. Schema v4. */
    val firmwareBuild: String? = null,
) {
    val isActive: Boolean get() = endWallMs == null
}

/** One recorded reading with the position known at that moment. ~30k rows per 4 h session. */
@Entity(
    tableName = "samples",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["sessionId", "wallMs"])],
)
data class SamplePoint(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val sessionId: Long,
    val wallMs: Long,
    val elapsedMs: Long,
    val cps: Double,
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    @ColumnInfo(defaultValue = "0") val doseRateErrPct: Double = 0.0,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val altitudeM: Double? = null,
)

/** Something that happened during a session (alarm, connect/disconnect, note, find…). See [EventKinds]. */
@Entity(
    tableName = "events",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["sessionId", "wallMs"])],
)
data class SessionEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val wallMs: Long,
    val kind: String,
    val level: AlarmLevel = AlarmLevel.NONE,
    /** Free-form payload, conventionally a small JSON object. */
    val payload: String = "",
)

/** Well-known [SessionEvent.kind] values. Unknown kinds are allowed. */
object EventKinds {
    const val ALARM = "alarm"
    const val ALARM_CLEARED = "alarm_cleared"
    const val CONNECTED = "connected"
    const val DISCONNECTED = "disconnected"
    const val BACKGROUND_CAPTURED = "background"
    const val FIND = "find"
    const val NOTE = "note"
    const val RECOVERED = "recovered"
    /** A crash-recovered session was reopened and continues recording (see `SessionRepository.startSession`). */
    const val RESUMED = "resumed"
    /** Session was imported from an external file (payload JSON includes `sha256` for dedupe). */
    const val IMPORTED = "imported"
}

/**
 * A marked spot (rock, outcrop, dump hotspot). Position is nullable because a find may be marked
 * before the first GNSS fix. [photoPaths] are file *names* relative to
 * [app.fieldtick.data.storage.FileStore.photosDir] (never absolute: profiles/restores move the dir).
 */
@Entity(
    tableName = "finds",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.SET_NULL)],
    indices = [
        Index("sessionId"), Index("wallMs"), Index("peakDoseRate"), Index("ratio"),
        Index("rockMeasurementId"), Index("spectrumId"), Index(value = ["uuid"], unique = true),
    ],
)
data class Find(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val sessionId: Long? = null,
    val wallMs: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val name: String = "",
    val note: String = "",
    val photoPaths: List<String> = emptyList(),
    /** Peak dose rate at the find, µSv/h. */
    val peakDoseRate: Double = 0.0,
    val peakCps: Double = 0.0,
    /** Peak / background ratio when a background was known. */
    val ratio: Double? = null,
    val rockMeasurementId: Long? = null,
    val spectrumId: Long? = null,
    val isPrivate: Boolean = true,
    /** When the find was last shared (card/export), epoch ms. */
    val sharedAt: Long? = null,
)

/** A stationary "rock measurement": background-subtracted net rate with statistics and a score. */
@Entity(
    tableName = "rock_measurements",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("findId"), Index("sessionId"), Index("score"), Index("wallMs"), Index(value = ["uuid"], unique = true)],
)
data class RockMeasurement(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val findId: Long? = null,
    val sessionId: Long? = null,
    val wallMs: Long,
    val durationS: Double,
    val netCps: Double,
    val netCpsSigma: Double,
    val grossCps: Double,
    /** Background used for the net rate, cps; 0 when no background was known (see [backgroundKnown]). */
    val backgroundCps: Double,
    /**
     * gross / background. **0 (not null) when the background was unknown** — check [backgroundKnown] before
     * showing it; kept non-null for schema compatibility with v1.
     */
    val ratio: Double,
    /** Contact dose rate, µSv/h. */
    val contactMicroSvH: Double,
    val peakCps: Double,
    val deviceSerial: String = "",
    val deviceModel: String = "",
    /** Detector sensitivity used for device-independent comparison. */
    val cpsPerMicroSvH: Double,
    /** True when the measurement reached its statistical target (not cut short). */
    val settled: Boolean,
    /** Device-independent ranking score (computed by :core:signal). */
    val score: Double,
    /**
     * A background was known when the measurement was taken, so [netCps], [ratio] and [score] are
     * background-subtracted values (otherwise "net" equals gross and [ratio] is 0). Added in schema v2;
     * rows migrated from v1 derive it from `ratio > 0 AND backgroundCps > 0` (the v1 writer stored 0 for both
     * when the background was unknown). Defaults to the same derivation for callers that don't pass it.
     */
    @ColumnInfo(defaultValue = "0")
    val backgroundKnown: Boolean = ratio > 0.0 && backgroundCps > 0.0,

    // ---- Standard-protocol metadata (schema v3; all null/0 for quick measurements and rows from v1/v2) ----------
    /** `RockProtocol.VERSION` the measurement followed; null = quick (non-standard) measurement. */
    val protocolVersion: Int? = null,
    /** No blocking compliance flag: ranked on the leaderboard by default. Always false without [protocolVersion]. */
    @ColumnInfo(defaultValue = "0")
    val compliant: Boolean = false,
    /** Bit mask of `RockFlag.bit` values (blocking and informational findings). */
    @ColumnInfo(defaultValue = "0")
    val protocolFlags: Int = 0,
    /** `RockGeometry` name (SPECIMEN, OUTCROP). */
    val geometry: String? = null,
    val caseOn: Boolean? = null,
    val bagged: Boolean? = null,
    /** Protocol minimum counting time, s. */
    val targetDurationS: Double? = null,
    /** Time actually counted (after warm-up, gaps not credited), s. */
    val accumulatedS: Double? = null,
    /** `BackgroundSource` name of the background used (CAPTURED, AUTO, UNKNOWN). */
    val backgroundSource: String? = null,
    /** Age of the captured background when counting started, s (null = automatic/unknown). */
    val backgroundAgeS: Double? = null,
    /** Peak count rate seen while searching for the hottest spot, cps. */
    val searchPeakCps: Double? = null,
    /** Largest relative deviation of a block mean from the overall mean (movement check). */
    val stabilityMaxDeviation: Double? = null,
    /** Rock-only spectrum stored with this measurement ([SpectrumSnapshot.id]; not a foreign key). */
    val spectrumId: Long? = null,
    /** The measurement this one repeats (re-positioned on the same rock). */
    val repeatOfRockId: Long? = null,
    /** Indicative isotope hint of the rock spectrum (`SourceHint` / `HintConfidence` names). Not an assay. */
    val isotopeHint: String? = null,
    val hintConfidence: String? = null,
    /** Continuum-subtracted net count rates in the standard K (1370–1570), U/Bi-214 (1660–1860), Th/Tl-208 (2410–2810 keV) windows, cps. */
    val kWindowCps: Double? = null,
    val uWindowCps: Double? = null,
    val thWindowCps: Double? = null,
    /** Shares (0..1) of the fitted line signal attributed to K-40, U-238 series and Th-232 series. */
    val kShare: Double? = null,
    val uShare: Double? = null,
    val thShare: Double? = null,

    // ---- Detector identity (schema v4) ---------------------------------------------------------------------------
    /** Detector driver id; older rows are RadiaCode. */
    @ColumnInfo(defaultValue = DEFAULT_DRIVER)
    val deviceDriver: String = DEFAULT_DRIVER,
    /** Per-device lookup key (see [Session.deviceKey]); blank on insert means [deviceSerial]. */
    @ColumnInfo(defaultValue = "")
    val deviceKey: String = "",
)

/**
 * A stored gamma spectrum. [counts] is persisted as a compressed BLOB (see [SpectrumCodec]).
 * Energy calibration: E(keV) = a0 + a1·ch + a2·ch².
 */
@Entity(
    tableName = "spectra",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.SET_NULL)],
    indices = [
        Index("sessionId"), Index("findId"), Index("startWallMs"),
        Index(value = ["deviceSerial", "isBackground"]), Index(value = ["deviceKey", "isBackground"]),
        Index(value = ["uuid"], unique = true),
    ],
)
class SpectrumSnapshot(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val sessionId: Long? = null,
    val findId: Long? = null,
    val startWallMs: Long,
    val endWallMs: Long,
    val realTimeS: Double,
    val liveTimeS: Double? = null,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val counts: LongArray,
    /** Denormalised for list screens (avoids decoding the BLOB). */
    val channels: Int = counts.size,
    val totalCounts: Long = counts.sum(),
    val deviceSerial: String = "",
    val deviceModel: String = "",
    val name: String = "",
    val note: String = "",
    val isBackground: Boolean = false,
    /** Detector driver id (schema v4); older rows are RadiaCode. */
    @ColumnInfo(defaultValue = DEFAULT_DRIVER)
    val deviceDriver: String = DEFAULT_DRIVER,
    /**
     * Per-device lookup key (see [Session.deviceKey]); background lookups match on it, never on [deviceSerial].
     * Blank on insert means [deviceSerial].
     */
    @ColumnInfo(defaultValue = "")
    val deviceKey: String = "",
) {
    /** Energy (keV) at a (fractional) channel. */
    fun energyKeV(channel: Double): Double = a0 + a1 * channel + a2 * channel * channel

    fun copy(
        id: Long = this.id, uuid: String = this.uuid, sessionId: Long? = this.sessionId, findId: Long? = this.findId,
        startWallMs: Long = this.startWallMs, endWallMs: Long = this.endWallMs, realTimeS: Double = this.realTimeS,
        liveTimeS: Double? = this.liveTimeS, a0: Double = this.a0, a1: Double = this.a1, a2: Double = this.a2,
        counts: LongArray = this.counts, deviceSerial: String = this.deviceSerial, deviceModel: String = this.deviceModel,
        name: String = this.name, note: String = this.note, isBackground: Boolean = this.isBackground,
        deviceDriver: String = this.deviceDriver, deviceKey: String = this.deviceKey,
    ) = SpectrumSnapshot(
        id, uuid, sessionId, findId, startWallMs, endWallMs, realTimeS, liveTimeS, a0, a1, a2, counts,
        counts.size, counts.sum(), deviceSerial, deviceModel, name, note, isBackground, deviceDriver, deviceKey,
    )

    override fun equals(other: Any?): Boolean = other is SpectrumSnapshot &&
        id == other.id && uuid == other.uuid && sessionId == other.sessionId && findId == other.findId &&
        startWallMs == other.startWallMs && endWallMs == other.endWallMs && realTimeS == other.realTimeS &&
        liveTimeS == other.liveTimeS && a0 == other.a0 && a1 == other.a1 && a2 == other.a2 &&
        counts.contentEquals(other.counts) && deviceSerial == other.deviceSerial && deviceModel == other.deviceModel &&
        name == other.name && note == other.note && isBackground == other.isBackground &&
        deviceDriver == other.deviceDriver && deviceKey == other.deviceKey

    override fun hashCode(): Int = 31 * uuid.hashCode() + counts.contentHashCode()

    override fun toString(): String =
        "SpectrumSnapshot(id=$id, uuid=$uuid, name=$name, channels=$channels, totalCounts=$totalCounts, realTimeS=$realTimeS)"
}

internal fun newUuid(): String = UUID.randomUUID().toString()

/** Driver id of rows written before schema v4 (and the default for callers that don't pass one). */
const val DEFAULT_DRIVER = "radiacode"

/*
 * Insert/update safety net: a row must never be stored with a blank `deviceKey` (per-device lookups match on it).
 * When the caller left it blank, the key is the serial — exactly the RadiaCode/simulator storage key. Applied by
 * the DAOs' `insert`/`update`, so every write path (repositories, recorder, tests, app code using a DAO) is covered.
 */

/** This session with a non-blank [Session.deviceKey] (blank → [Session.deviceSerial]). */
fun Session.withDeviceKey(): Session = if (deviceKey.isBlank()) copy(deviceKey = deviceSerial) else this

/** This measurement with a non-blank [RockMeasurement.deviceKey] (blank → [RockMeasurement.deviceSerial]). */
fun RockMeasurement.withDeviceKey(): RockMeasurement = if (deviceKey.isBlank()) copy(deviceKey = deviceSerial) else this

/** This spectrum with a non-blank [SpectrumSnapshot.deviceKey] (blank → [SpectrumSnapshot.deviceSerial]). */
fun SpectrumSnapshot.withDeviceKey(): SpectrumSnapshot = if (deviceKey.isBlank()) copy(deviceKey = deviceSerial) else this
