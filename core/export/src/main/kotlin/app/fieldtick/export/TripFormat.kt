package app.fieldtick.export

import app.fieldtick.codec.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.min

/*
 * FieldTick trip file (`*.fieldtick`, MIME `application/vnd.fieldtick.trip+zip`): server-less sharing of one or
 * more sessions with the finds, optional photos and optional spectra of a prospecting trip. Spec: docs/IMPORT_FORMATS.md.
 *
 *   manifest.json             {"format":"fieldtick.trip","formatVersion":1, ...}   (required, <= 64 KiB)
 *   sessions/<uuid>.json      one session: metadata + columnar samples (authoritative track data)
 *   finds.geojson             RFC 7946 FeatureCollection, one Point per find (properties carry the find data)
 *   photos/<name>.jpg         optional, downscaled, metadata-stripped JPEGs referenced by the finds
 *   voice/<find-uuid>-<n>.m4a optional voice notes (AAC in MP4) of the finds, only when the sender chose to include them
 *   spectra/<uuid>.json       optional gamma spectra (counts per channel + calibration)
 *   areas.geojson             optional (additive, still formatVersion 1): the saved survey areas the sessions were walked in,
 *                             one Polygon feature each (holes as further rings); readers that do not know it ignore it
 *
 * The file holds NO device identifiers (serial numbers, MACs, ...): only the public model name. Everything is
 * identified by stable UUIDs so a re-import never duplicates a session, find or spectrum.
 */

/** Why a trip file was rejected. */
enum class TripError { NOT_A_TRIP, UNSUPPORTED_VERSION, UNSAFE_PATH, ZIP_BOMB, TOO_LARGE, CORRUPT }

/** Thrown by [TripArchive] / [TripWriter] when a file is not a valid, safe trip file. */
class TripException(val code: TripError, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Format constants and the limits the reader enforces. Binary units (KiB/MiB/GiB), as in `ImportSizeCaps`. */
object TripFormat {
    const val FORMAT = "fieldtick.trip"
    const val VERSION = 1
    const val EXTENSION = "fieldtick"
    const val MIME = "application/vnd.fieldtick.trip+zip"
    const val MANIFEST = "manifest.json"
    const val FINDS = "finds.geojson"
    const val AREAS = "areas.geojson"
    const val SESSIONS_DIR = "sessions/"
    const val SPECTRA_DIR = "spectra/"
    const val PHOTOS_DIR = "photos/"
    const val VOICE_DIR = "voice/"

    /** Compressed size of a trip file `ImportSizeCaps.TRIP_BYTES` mirrors this. */
    const val MAX_FILE_BYTES: Long = 256L * 1024 * 1024

    /** Total decompressed bytes read from one archive. Mirrors `ImportSizeCaps.TRIP_UNCOMPRESSED_BYTES`. */
    const val MAX_UNCOMPRESSED_BYTES: Long = 1L * 1024 * 1024 * 1024
    const val MAX_ENTRIES: Int = 10_000
    const val MAX_MANIFEST_BYTES: Int = 64 * 1024
    const val MAX_SESSION_JSON_BYTES: Int = 32 * 1024 * 1024
    const val MAX_FINDS_BYTES: Int = 16 * 1024 * 1024
    const val MAX_AREAS_BYTES: Int = 4 * 1024 * 1024
    const val MAX_AREAS: Int = 200
    const val MAX_AREA_RING_POINTS: Int = 2_000
    const val MAX_AREA_HOLES: Int = 20
    const val MAX_SPECTRUM_BYTES: Int = 4 * 1024 * 1024
    const val MAX_PHOTO_BYTES: Int = 8 * 1024 * 1024

    /** One voice note: 2 minutes of speech-quality AAC is about 0.5 MiB; this leaves room for other encoders. */
    const val MAX_VOICE_BYTES: Int = 4 * 1024 * 1024
    const val MAX_VOICE_NOTES_PER_FIND: Int = 20
    const val MAX_SESSIONS: Int = 500
    const val MAX_FINDS: Int = 50_000
    const val MAX_SAMPLES_PER_SESSION: Int = 500_000
    const val MAX_CHANNELS: Int = 16_384
    const val MAX_PHOTO_PIXELS: Long = 40_000_000L

    private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val SAFE_STEM = "[A-Za-z0-9_-]{1,100}"
    private val SESSION_ENTRY = Regex("^sessions/($SAFE_STEM)\\.json$")
    private val SPECTRUM_ENTRY = Regex("^spectra/($SAFE_STEM)\\.json$")
    private val PHOTO_ENTRY = Regex("^photos/$SAFE_STEM\\.jpe?g$")
    private val VOICE_ENTRY = Regex("^voice/$SAFE_STEM\\.m4a$")

    /** Canonical lower-case UUID, or null when [s] is not one. */
    fun normalizeUuid(s: String?): String? = s?.trim()?.lowercase()?.takeIf { UUID.matches(it) }

    fun sessionEntry(uuid: String) = "$SESSIONS_DIR$uuid.json"
    fun spectrumEntry(uuid: String) = "$SPECTRA_DIR$uuid.json"
    fun photoEntry(findUuid: String, index: Int) = "$PHOTOS_DIR$findUuid-$index.jpg"
    fun voiceEntry(findUuid: String, index: Int) = "$VOICE_DIR$findUuid-$index.m4a"

    internal fun isSessionEntry(name: String) = SESSION_ENTRY.matches(name)
    internal fun isSpectrumEntry(name: String) = SPECTRUM_ENTRY.matches(name)
    internal fun isPhotoEntry(name: String) = PHOTO_ENTRY.matches(name)
    internal fun isVoiceEntry(name: String) = VOICE_ENTRY.matches(name)

    /** True when [bytes] start like an MP4/M4A container (an `ftyp` box), which is what the app records. */
    fun isMp4Audio(bytes: ByteArray): Boolean =
        bytes.size > 16 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()

    /** Rejects zip-slip style names: absolute, `..`, backslashes, drive letters, NUL. */
    internal fun checkSafeName(name: String) {
        if (name.isEmpty() || name.length > 255 || name.contains('\u0000') || name.startsWith("/") ||
            name.contains('\\') || name.contains(':') || name.split('/').any { it == ".." || it == "." }
        ) {
            throw TripException(TripError.UNSAFE_PATH, "Unsafe path in archive: ${name.take(80)}")
        }
    }

    /** Free text from a file: control characters removed (newlines kept when [multiline]) and bounded. */
    internal fun clean(s: String?, max: Int, multiline: Boolean = false): String {
        if (s == null) return ""
        val b = StringBuilder(min(s.length, max))
        for (c in s) {
            if (b.length >= max) break
            when {
                c == '\n' && multiline -> b.append(c)
                c == '\r' || c == '\t' -> b.append(' ')
                c < ' ' || c == '\u007f' || c == '\u2028' || c == '\u2029' -> Unit
                else -> b.append(c)
            }
        }
        return b.toString().trim()
    }
}

// ---------------------------------------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------------------------------------

/** `manifest.json`. Counts are informational; the reader trusts only what it actually parses. */
data class TripManifest(
    val formatVersion: Int = TripFormat.VERSION,
    val appVersion: String = "",
    val createdAtMs: Long,
    val tripUuid: String,
    val title: String = "",
    /** User-entered display name; empty by default. Never an account or device identifier. */
    val author: String = "",
    /** 0 = exact positions, otherwise positions were snapped to a grid of this many metres. */
    val roundedToM: Int = 0,
    val sessionCount: Int = 0,
    val findCount: Int = 0,
    val photoCount: Int = 0,
    val voiceNoteCount: Int = 0,
    val spectrumCount: Int = 0,
    /** Saved areas in `areas.geojson` (0 when the section is absent, as in files from older versions). */
    val areaCount: Int = 0,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/**
 * One session: metadata and columnar samples. Missing values (no GNSS fix, no altitude, ...) are `NaN` in the
 * double arrays and `null` in the JSON. All arrays have the length of [wallMs].
 */
class TripTrack(
    val uuid: String,
    val name: String,
    val note: String,
    val startMs: Long,
    val endMs: Long,
    /** Public model name only, e.g. `RadiaCode-110` (never a serial). */
    val deviceModel: String,
    val deviceDriver: String,
    val backgroundCps: Double? = null,
    val backgroundMicroSvH: Double? = null,
    val backgroundCapturedAtMs: Long? = null,
    val maxDoseRate: Double = 0.0,
    val maxCps: Double = 0.0,
    val sessionDoseMicroSv: Double = 0.0,
    val distanceM: Double = 0.0,
    val wallMs: LongArray,
    val cps: DoubleArray,
    val cpsErrPct: DoubleArray,
    val doseRateMicroSvH: DoubleArray,
    val doseRateErrPct: DoubleArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    val accuracyM: DoubleArray,
    val altitudeM: DoubleArray,
    /** Display name of whoever walked this track (a group member); empty for the sender's own sessions. Additive field, readers that do not know it ignore it. */
    val author: String = "",
) {
    val sampleCount: Int get() = wallMs.size

    override fun equals(other: Any?): Boolean = other is TripTrack &&
        uuid == other.uuid && name == other.name && note == other.note && startMs == other.startMs &&
        endMs == other.endMs && deviceModel == other.deviceModel && deviceDriver == other.deviceDriver &&
        backgroundCps == other.backgroundCps && backgroundMicroSvH == other.backgroundMicroSvH &&
        backgroundCapturedAtMs == other.backgroundCapturedAtMs && maxDoseRate == other.maxDoseRate &&
        maxCps == other.maxCps && sessionDoseMicroSv == other.sessionDoseMicroSv && distanceM == other.distanceM &&
        wallMs.contentEquals(other.wallMs) && cps.contentEquals(other.cps) && cpsErrPct.contentEquals(other.cpsErrPct) &&
        doseRateMicroSvH.contentEquals(other.doseRateMicroSvH) && doseRateErrPct.contentEquals(other.doseRateErrPct) &&
        lat.contentEquals(other.lat) && lon.contentEquals(other.lon) && accuracyM.contentEquals(other.accuracyM) &&
        altitudeM.contentEquals(other.altitudeM) && author == other.author

    override fun hashCode(): Int = 31 * uuid.hashCode() + wallMs.contentHashCode()
    override fun toString(): String = "TripTrack(uuid=$uuid, name=$name, samples=$sampleCount)"
}

/** Rock-measurement summary attached to a find (informational; the importer does not recreate measurements). */
data class TripRock(
    val score: Double? = null,
    val netCps: Double? = null,
    val contactMicroSvH: Double? = null,
    val ratio: Double? = null,
    val settled: Boolean? = null,
    val isotopeHint: String? = null,
    val geometry: String? = null,
)

/** Reference from a find to a voice note entry of the archive. */
data class TripVoiceRef(
    val entry: String,
    val label: String = "",
    val durationMs: Long = 0,
    val createdMs: Long = 0,
)

/** One find. [lat]/[lon] are `NaN` when the find has no position (`geometry: null` in the GeoJSON). */
data class TripFind(
    val uuid: String,
    val sessionUuid: String? = null,
    val name: String = "",
    val note: String = "",
    val wallMs: Long,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val accuracyM: Double? = null,
    val doseRateMicroSvH: Double = 0.0,
    val cps: Double = 0.0,
    val ratio: Double? = null,
    val deviceModel: String? = null,
    /** Entry names (`photos/….jpg`) of this find's photos that are in the archive. */
    val photos: List<String> = emptyList(),
    /** Voice notes of this find that are in the archive (only when the sender included them). */
    val voiceNotes: List<TripVoiceRef> = emptyList(),
    val spectrumUuid: String? = null,
    val rock: TripRock? = null,
    /** Display name of the group member who made the find; empty for the sender's own finds. */
    val author: String = "",
) {
    val hasPosition: Boolean get() = lat.isFinite() && lon.isFinite()
}

/** One spectrum (never flagged as a background: a friend's background does not describe your detector). */
class TripSpectrum(
    val uuid: String,
    val findUuid: String? = null,
    val sessionUuid: String? = null,
    val name: String = "",
    val note: String = "",
    val startMs: Long,
    val endMs: Long,
    val realTimeS: Double,
    val liveTimeS: Double? = null,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val deviceModel: String = "",
    val counts: LongArray,
    /** Cubic calibration term (KC761); written as a fourth `calibration` value only when non-zero. */
    val a3: Double = 0.0,
    /** Where the calibration came from (optional `calibrationSource`, [app.fieldtick.model.CalibrationProvenance.summary]). */
    val calibration: app.fieldtick.model.CalibrationProvenance? = null,
) {
    override fun equals(other: Any?): Boolean = other is TripSpectrum &&
        uuid == other.uuid && findUuid == other.findUuid && sessionUuid == other.sessionUuid && name == other.name &&
        note == other.note && startMs == other.startMs && endMs == other.endMs && realTimeS == other.realTimeS &&
        liveTimeS == other.liveTimeS && a0 == other.a0 && a1 == other.a1 && a2 == other.a2 &&
        deviceModel == other.deviceModel && counts.contentEquals(other.counts) && a3 == other.a3 &&
        calibration == other.calibration

    override fun hashCode(): Int = 31 * uuid.hashCode() + counts.contentHashCode()
    override fun toString(): String = "TripSpectrum(uuid=$uuid, name=$name, channels=${counts.size})"
}

/** A position of an area ring. */
data class TripPoint(val lat: Double, val lon: Double)

/**
 * A saved survey area (a polygon the sender drew, walked round or picked): the ground a sweep was planned for. [circle] only
 * says how it was made (so it can be edited as a circle); the polygon is what counts. Rings are open (no repeated first point).
 */
data class TripArea(
    val name: String,
    val outer: List<TripPoint>,
    val holes: List<List<TripPoint>> = emptyList(),
    val circle: Boolean = false,
)

/** A photo to put in the archive; [bytes] is called once and must return an already downscaled, metadata-free JPEG. */
class TripPhoto(val entryName: String, val bytes: () -> ByteArray?)

/** A voice note to put in the archive; [bytes] is called once and returns the `.m4a` file content. */
class TripVoiceNote(val entryName: String, val bytes: () -> ByteArray?)

/** Everything [TripWriter] needs. Positions in [tracks] / [finds] are final (already rounded when requested). */
class TripContent(
    val tripUuid: String,
    val title: String,
    val author: String,
    val appVersion: String,
    val createdAtMs: Long,
    val roundedToM: Int,
    val tracks: List<TripTrack>,
    val finds: List<TripFind>,
    val spectra: List<TripSpectrum> = emptyList(),
    val photos: List<TripPhoto> = emptyList(),
    val voiceNotes: List<TripVoiceNote> = emptyList(),
    /** Saved areas the shared sessions were walked in (optional section). */
    val areas: List<TripArea> = emptyList(),
)

// ---------------------------------------------------------------------------------------------------------
// Privacy helpers
// ---------------------------------------------------------------------------------------------------------

/** Snaps positions to a grid (same deterministic grid as [CoordinateBlur]) and drops altitude and accuracy detail. */
object TripPrivacy {
    private fun valid(lat: Double, lon: Double) =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    /** [meters] `<= 0` returns the track unchanged. Samples without a valid position keep none. */
    fun round(t: TripTrack, meters: Int): TripTrack {
        if (meters <= 0) return t
        val n = t.sampleCount
        val lat = DoubleArray(n) { Double.NaN }
        val lon = DoubleArray(n) { Double.NaN }
        val acc = DoubleArray(n) { Double.NaN }
        for (i in 0 until n) {
            if (!valid(t.lat[i], t.lon[i])) continue
            val b = CoordinateBlur.blur(t.lat[i], t.lon[i], meters)
            lat[i] = b.lat; lon[i] = b.lon; acc[i] = meters.toDouble()
        }
        return TripTrack(
            t.uuid, t.name, "", t.startMs, t.endMs, t.deviceModel, t.deviceDriver, t.backgroundCps, t.backgroundMicroSvH,
            t.backgroundCapturedAtMs, t.maxDoseRate, t.maxCps, t.sessionDoseMicroSv, t.distanceM,
            t.wallMs, t.cps, t.cpsErrPct, t.doseRateMicroSvH, t.doseRateErrPct, lat, lon, acc, DoubleArray(n) { Double.NaN }, t.author,
        )
    }

    /** Area with every corner snapped to the grid (corners that collapse onto each other are merged; fewer than 3 left = none). */
    fun round(a: TripArea, meters: Int): TripArea? {
        if (meters <= 0) return a
        fun ring(r: List<TripPoint>): List<TripPoint> {
            val out = ArrayList<TripPoint>()
            for (p in r) {
                if (!valid(p.lat, p.lon)) continue
                val b = CoordinateBlur.blur(p.lat, p.lon, meters)
                val q = TripPoint(b.lat, b.lon)
                if (out.lastOrNull() != q) out += q
            }
            if (out.size > 1 && out.first() == out.last()) out.removeAt(out.lastIndex)
            return out
        }
        val outer = ring(a.outer)
        if (outer.size < 3) return null
        return a.copy(outer = outer, holes = a.holes.map(::ring).filter { it.size >= 3 }, circle = false)
    }

    /** Find with a snapped position and no free-text note and no voice notes (they may well describe the exact spot). */
    fun round(f: TripFind, meters: Int): TripFind {
        if (meters <= 0) return f
        if (!valid(f.lat, f.lon)) return f.copy(lat = Double.NaN, lon = Double.NaN, accuracyM = null, note = "", voiceNotes = emptyList())
        val b = CoordinateBlur.blur(f.lat, f.lon, meters)
        return f.copy(lat = b.lat, lon = b.lon, accuracyM = meters.toDouble(), note = "", voiceNotes = emptyList())
    }
}

// ---------------------------------------------------------------------------------------------------------
// Writer
// ---------------------------------------------------------------------------------------------------------

/** Writes a trip file. Pure JVM; the caller supplies final data (privacy applied, photos processed). */
object TripWriter {
    fun write(content: TripContent, out: OutputStream) {
        val photoNames = HashSet<String>()
        for (p in content.photos) {
            if (!TripFormat.isPhotoEntry(p.entryName)) throw IllegalArgumentException("Bad photo entry ${p.entryName}")
            require(photoNames.add(p.entryName)) { "Duplicate photo entry ${p.entryName}" }
        }
        val voiceNames = HashSet<String>()
        for (v in content.voiceNotes) {
            if (!TripFormat.isVoiceEntry(v.entryName)) throw IllegalArgumentException("Bad voice entry ${v.entryName}")
            require(voiceNames.add(v.entryName)) { "Duplicate voice entry ${v.entryName}" }
        }
        val written = HashSet<String>()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(6)
            fun entry(name: String) {
                zip.putNextEntry(ZipEntry(name).apply { time = content.createdAtMs })
            }

            fun json(name: String, body: (JsonWriter) -> Unit) {
                entry(name)
                val w = zip.writer(Charsets.UTF_8)
                val j = JsonWriter(w, pretty = false, endWithNewline = true)
                body(j)
                j.flush()
                w.flush()
                zip.closeEntry()
            }

            // Photos first so the manifest can state the number that really made it into the archive.
            val photoOk = ArrayList<String>()
            for (p in content.photos) {
                val bytes = runCatching { p.bytes() }.getOrNull() ?: continue
                if (bytes.isEmpty() || bytes.size > TripFormat.MAX_PHOTO_BYTES) continue
                entry(p.entryName)
                zip.write(bytes)
                zip.closeEntry()
                photoOk += p.entryName
            }
            val photoSet = photoOk.toHashSet()
            val voiceOk = ArrayList<String>()
            for (v in content.voiceNotes) {
                val bytes = runCatching { v.bytes() }.getOrNull() ?: continue
                if (bytes.isEmpty() || bytes.size > TripFormat.MAX_VOICE_BYTES || !TripFormat.isMp4Audio(bytes)) continue
                entry(v.entryName)
                zip.write(bytes)
                zip.closeEntry()
                voiceOk += v.entryName
            }
            val voiceSet = voiceOk.toHashSet()
            val areas = content.areas.filter { it.outer.size >= 3 }.take(TripFormat.MAX_AREAS)
            val finds = content.finds.map { f -> f.copy(photos = f.photos.filter { it in photoSet }, voiceNotes = f.voiceNotes.filter { it.entry in voiceSet }) }

            val starts = content.tracks.map { it.startMs } + finds.map { it.wallMs }
            val ends = content.tracks.map { it.endMs } + finds.map { it.wallMs }
            val manifest = TripManifest(
                appVersion = content.appVersion,
                createdAtMs = content.createdAtMs,
                tripUuid = content.tripUuid,
                title = content.title,
                author = content.author,
                roundedToM = content.roundedToM,
                sessionCount = content.tracks.size,
                findCount = finds.size,
                photoCount = photoOk.size,
                voiceNoteCount = voiceOk.size,
                spectrumCount = content.spectra.size,
                areaCount = areas.size,
                startMs = starts.minOrNull(),
                endMs = ends.maxOrNull(),
            )
            json(TripFormat.MANIFEST) { writeManifest(it, manifest) }
            for (t in content.tracks) {
                val name = TripFormat.sessionEntry(t.uuid)
                require(written.add(name)) { "Duplicate session ${t.uuid}" }
                json(name) { writeTrack(it, t) }
            }
            if (finds.isNotEmpty()) json(TripFormat.FINDS) { writeFinds(it, finds) }
            if (areas.isNotEmpty()) json(TripFormat.AREAS) { writeAreas(it, areas) }
            for (s in content.spectra) {
                val name = TripFormat.spectrumEntry(s.uuid)
                require(written.add(name)) { "Duplicate spectrum ${s.uuid}" }
                json(name) { writeSpectrum(it, s) }
            }
        }
    }

    private fun writeManifest(j: JsonWriter, m: TripManifest) {
        j.beginObject()
        j.name("format").value(TripFormat.FORMAT)
        j.name("formatVersion").value(m.formatVersion.toLong())
        j.name("appVersion").value(m.appVersion)
        j.name("createdAtMs").value(m.createdAtMs)
        j.name("createdAt").value(ExportFormat.isoUtcSeconds(m.createdAtMs))
        j.name("tripUuid").value(m.tripUuid)
        j.name("title").value(m.title)
        j.name("author").value(m.author)
        j.name("positions").value(if (m.roundedToM > 0) "rounded" else "exact")
        j.name("roundedToM").value(m.roundedToM.toLong())
        j.name("sessionCount").value(m.sessionCount.toLong())
        j.name("findCount").value(m.findCount.toLong())
        j.name("photoCount").value(m.photoCount.toLong())
        if (m.voiceNoteCount > 0) j.name("voiceNoteCount").value(m.voiceNoteCount.toLong())
        j.name("spectrumCount").value(m.spectrumCount.toLong())
        if (m.areaCount > 0) j.name("areaCount").value(m.areaCount.toLong())
        m.startMs?.let { j.name("startMs").value(it) }
        m.endMs?.let { j.name("endMs").value(it) }
        j.endObject()
    }

    private fun writeTrack(j: JsonWriter, t: TripTrack) {
        j.beginObject()
        j.name("uuid").value(t.uuid)
        j.name("name").value(t.name)
        j.name("note").value(t.note)
        if (t.author.isNotBlank()) j.name("author").value(t.author)
        j.name("startMs").value(t.startMs)
        j.name("endMs").value(t.endMs)
        j.name("device").beginObject()
        j.name("model").value(t.deviceModel)
        j.name("driver").value(t.deviceDriver)
        j.endObject()
        if (t.backgroundCps != null || t.backgroundMicroSvH != null) {
            j.name("background").beginObject()
            j.name("cps").value(t.backgroundCps, 4)
            j.name("microSvH").value(t.backgroundMicroSvH, 6)
            t.backgroundCapturedAtMs?.let { j.name("capturedAtMs").value(it) }
            j.endObject()
        }
        j.name("stats").beginObject()
        j.name("maxDoseRateMicroSvH").value(t.maxDoseRate, 6)
        j.name("maxCps").value(t.maxCps, 4)
        j.name("doseMicroSv").value(t.sessionDoseMicroSv, 6)
        j.name("distanceM").value(t.distanceM, 2)
        j.endObject()
        j.name("samples").beginObject()
        j.name("wallMs").beginArray(compact = true).also { t.wallMs.forEach { v -> j.value(v) } }.endArray()
        doubles(j, "cps", t.cps, 4)
        doubles(j, "cpsErrPct", t.cpsErrPct, 3)
        doubles(j, "doseRateMicroSvH", t.doseRateMicroSvH, 6)
        doubles(j, "doseRateErrPct", t.doseRateErrPct, 3)
        doubles(j, "lat", t.lat, 7)
        doubles(j, "lon", t.lon, 7)
        doubles(j, "accuracyM", t.accuracyM, 2)
        doubles(j, "altitudeM", t.altitudeM, 2)
        j.endObject()
        j.endObject()
    }

    private fun doubles(j: JsonWriter, name: String, a: DoubleArray, decimals: Int) {
        j.name(name).beginArray(compact = true)
        for (v in a) j.value(v, decimals)
        j.endArray()
    }

    private fun writeFinds(j: JsonWriter, finds: List<TripFind>) {
        j.beginObject()
        j.name("type").value("FeatureCollection")
        j.name("features").beginArray()
        for (f in finds) {
            j.beginObject()
            j.name("type").value("Feature")
            j.name("geometry")
            if (f.hasPosition) {
                j.beginObject()
                j.name("type").value("Point")
                j.name("coordinates").beginArray(compact = true)
                j.value(f.lon, 7); j.value(f.lat, 7)
                j.endArray()
                j.endObject()
            } else {
                j.nullValue()
            }
            j.name("properties").beginObject()
            j.name("uuid").value(f.uuid)
            f.sessionUuid?.let { j.name("sessionUuid").value(it) }
            j.name("name").value(f.name)
            if (f.note.isNotBlank()) j.name("note").value(f.note)
            j.name("timeMs").value(f.wallMs)
            j.name("time").value(ExportFormat.isoUtcMillis(f.wallMs))
            j.name("doseRateMicroSvH").value(f.doseRateMicroSvH, 6)
            j.name("cps").value(f.cps, 4)
            f.ratio?.let { j.name("ratioBackground").value(it, 3) }
            f.accuracyM?.let { j.name("accuracyM").value(it, 2) }
            if (f.author.isNotBlank()) j.name("author").value(f.author)
            f.deviceModel?.let { j.name("deviceModel").value(it) }
            if (f.photos.isNotEmpty()) {
                j.name("photos").beginArray()
                f.photos.forEach { j.value(it) }
                j.endArray()
            }
            if (f.voiceNotes.isNotEmpty()) {
                j.name("voiceNotes").beginArray()
                for (v in f.voiceNotes) {
                    j.beginObject()
                    j.name("entry").value(v.entry)
                    if (v.label.isNotBlank()) j.name("name").value(v.label)
                    j.name("durationMs").value(v.durationMs)
                    j.name("createdMs").value(v.createdMs)
                    j.endObject()
                }
                j.endArray()
            }
            f.spectrumUuid?.let { j.name("spectrumUuid").value(it) }
            f.rock?.let { r ->
                j.name("rock").beginObject()
                r.score?.let { j.name("score").value(it, 3) }
                r.netCps?.let { j.name("netCps").value(it, 4) }
                r.contactMicroSvH?.let { j.name("contactMicroSvH").value(it, 6) }
                r.ratio?.let { j.name("ratio").value(it, 3) }
                r.settled?.let { j.name("settled").value(it) }
                r.isotopeHint?.let { j.name("isotopeHint").value(it) }
                r.geometry?.let { j.name("geometry").value(it) }
                j.endObject()
            }
            j.endObject()
            j.endObject()
        }
        j.endArray()
        j.endObject()
    }

    private fun writeAreas(j: JsonWriter, areas: List<TripArea>) {
        fun ring(r: List<TripPoint>) {
            j.beginArray()
            // GeoJSON rings are closed: first point repeated at the end.
            for (p in r + r.first()) { j.beginArray(compact = true); j.value(p.lon, 7); j.value(p.lat, 7); j.endArray() }
            j.endArray()
        }
        j.beginObject()
        j.name("type").value("FeatureCollection")
        j.name("features").beginArray()
        for (a in areas) {
            j.beginObject()
            j.name("type").value("Feature")
            j.name("geometry").beginObject()
            j.name("type").value("Polygon")
            j.name("coordinates").beginArray()
            ring(a.outer)
            for (h in a.holes) if (h.size >= 3) ring(h)
            j.endArray()
            j.endObject()
            j.name("properties").beginObject()
            j.name("name").value(a.name)
            j.name("kind").value(if (a.circle) "circle" else "polygon")
            j.endObject()
            j.endObject()
        }
        j.endArray()
        j.endObject()
    }

    private fun writeSpectrum(j: JsonWriter, s: TripSpectrum) {
        j.beginObject()
        j.name("uuid").value(s.uuid)
        s.findUuid?.let { j.name("findUuid").value(it) }
        s.sessionUuid?.let { j.name("sessionUuid").value(it) }
        j.name("name").value(s.name)
        if (s.note.isNotBlank()) j.name("note").value(s.note)
        j.name("startMs").value(s.startMs)
        j.name("endMs").value(s.endMs)
        j.name("realTimeS").value(s.realTimeS, 4)
        s.liveTimeS?.let { j.name("liveTimeS").value(it, 4) }
        j.name("calibration").beginArray(compact = true)
        j.value(s.a0, 9); j.value(s.a1, 9); j.value(s.a2, 12)
        if (s.a3 != 0.0) j.value(s.a3, 20)
        j.endArray()
        s.calibration?.let { j.name("calibrationSource").value(CalibrationFormats.provenanceText(it)) }
        j.name("deviceModel").value(s.deviceModel)
        j.name("counts").beginArray(compact = true)
        s.counts.forEach { j.value(it) }
        j.endArray()
        j.endObject()
    }
}

// ---------------------------------------------------------------------------------------------------------
// Reader
// ---------------------------------------------------------------------------------------------------------

/**
 * A validated, opened trip file. [open] checks the entry table (count, names, duplicates, declared sizes) and
 * parses the manifest; everything else is read on demand. Decompression is always bounded by actually counting
 * the bytes read (per entry and per archive) because declared sizes in a zip can lie. Nothing is ever extracted
 * to a path derived from an entry name.
 */
class TripArchive private constructor(
    private val zip: ZipFile,
    val manifest: TripManifest,
    val sessionEntries: List<String>,
    val spectrumEntries: List<String>,
    val photoEntries: List<String>,
    val hasFinds: Boolean,
    /** `voice/….m4a` entries (the sender chose to include voice notes). */
    val voiceEntries: List<String> = emptyList(),
    /** `areas.geojson` is present (the sender included the saved areas the sessions were walked in). */
    val hasAreas: Boolean = false,
) : Closeable {
    private var budget = TripFormat.MAX_UNCOMPRESSED_BYTES

    override fun close() = zip.close()

    fun readTrack(entry: String): TripTrack {
        val root = parseJson(entry, TripFormat.MAX_SESSION_JSON_BYTES)
        val track = parseTrack(root as? Map<*, *> ?: corrupt(entry))
        // The entry name is the identity used for previews and dedupe: it must be the session's own uuid.
        if (entry != TripFormat.sessionEntry(track.uuid)) throw TripException(TripError.CORRUPT, "$entry does not match its session uuid")
        return track
    }

    fun readSpectrum(entry: String): TripSpectrum {
        val root = parseJson(entry, TripFormat.MAX_SPECTRUM_BYTES)
        val spectrum = parseSpectrum(root as? Map<*, *> ?: corrupt(entry))
        if (entry != TripFormat.spectrumEntry(spectrum.uuid)) throw TripException(TripError.CORRUPT, "$entry does not match its spectrum uuid")
        return spectrum
    }

    /** All finds; photo references that point at entries missing from the archive are dropped. */
    fun readFinds(): List<TripFind> {
        if (!hasFinds) return emptyList()
        val root = parseJson(TripFormat.FINDS, TripFormat.MAX_FINDS_BYTES) as? Map<*, *> ?: corrupt(TripFormat.FINDS)
        val features = root["features"] as? List<*> ?: corrupt(TripFormat.FINDS)
        if (features.size > TripFormat.MAX_FINDS) throw TripException(TripError.TOO_LARGE, "Too many finds")
        val available = photoEntries.toHashSet()
        val availableVoice = voiceEntries.toHashSet()
        return features.mapNotNull { parseFind(it as? Map<*, *> ?: return@mapNotNull null, available, availableVoice) }
    }

    /**
     * The saved areas of the trip (empty without the optional section). Damaged or implausible areas are skipped one by one:
     * rings need 3 to [TripFormat.MAX_AREA_RING_POINTS] valid corners.
     */
    fun readAreas(): List<TripArea> {
        if (!hasAreas) return emptyList()
        val root = parseJson(TripFormat.AREAS, TripFormat.MAX_AREAS_BYTES) as? Map<*, *> ?: corrupt(TripFormat.AREAS)
        val features = root["features"] as? List<*> ?: corrupt(TripFormat.AREAS)
        return features.take(TripFormat.MAX_AREAS).mapNotNull { parseArea(it as? Map<*, *> ?: return@mapNotNull null) }
    }

    /** The bytes of a photo entry (<= [TripFormat.MAX_PHOTO_BYTES]); the caller validates and sanitises them. */
    fun readPhoto(entry: String): ByteArray = readEntry(entry, TripFormat.MAX_PHOTO_BYTES)

    /** The bytes of a voice entry (<= [TripFormat.MAX_VOICE_BYTES]); the caller checks them with [TripFormat.isMp4Audio]. */
    fun readVoice(entry: String): ByteArray = readEntry(entry, TripFormat.MAX_VOICE_BYTES)

    private fun readEntry(name: String, max: Int): ByteArray {
        val e = zip.getEntry(name) ?: throw TripException(TripError.CORRUPT, "Missing entry $name")
        val out = ByteArrayOutputStream(min(1L shl 20, maxOf(e.size, 4096L)).toInt())
        try {
            zip.getInputStream(e).use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    budget -= n
                    if (total > max) throw TripException(TripError.ZIP_BOMB, "Entry $name is larger than its limit")
                    if (budget < 0) throw TripException(TripError.ZIP_BOMB, "Archive expands beyond its limit")
                    out.write(buf, 0, n)
                }
            }
        } catch (t: TripException) {
            throw t
        } catch (t: IOException) {
            // A truncated or damaged deflate stream surfaces as EOFException / ZipException: typed failure for the importer.
            throw TripException(TripError.CORRUPT, "Entry $name is damaged", t)
        }
        return out.toByteArray()
    }

    private fun parseJson(name: String, max: Int): Any? {
        val text = readEntry(name, max).toString(Charsets.UTF_8)
        return try {
            JsonReader.parse(text)
        } catch (e: ExportFormatException) {
            throw TripException(TripError.CORRUPT, "$name is not valid JSON", e)
        }
    }

    companion object {
        /** Opens and validates [file]. Throws [TripException]; the archive is closed on failure. */
        fun open(file: File): TripArchive {
            if (file.length() > TripFormat.MAX_FILE_BYTES) throw TripException(TripError.TOO_LARGE, "Trip file is too large")
            val zip = try {
                ZipFile(file)
            } catch (e: ZipException) {
                throw TripException(TripError.NOT_A_TRIP, "Not a zip archive", e)
            } catch (e: java.io.EOFException) {
                // A truncated file ends inside the central directory: ZipFile reports it as EOFException, not ZipException.
                throw TripException(TripError.NOT_A_TRIP, "Truncated zip archive", e)
            }
            try {
                return validate(zip)
            } catch (t: Throwable) {
                runCatching { zip.close() }
                // Damaged central directories and bad entry encodings surface as ZipException / IllegalArgumentException.
                if (t is TripException || t is Error) throw t
                if (t is IOException || t is IllegalArgumentException || t is IllegalStateException) {
                    throw TripException(TripError.CORRUPT, "Damaged trip archive", t)
                }
                throw t
            }
        }

        private fun validate(zip: ZipFile): TripArchive {
            if (zip.size() > TripFormat.MAX_ENTRIES) throw TripException(TripError.ZIP_BOMB, "Too many entries")
            val seen = HashSet<String>()
            val sessions = ArrayList<String>()
            val spectra = ArrayList<String>()
            val photos = ArrayList<String>()
            val voice = ArrayList<String>()
            var hasFinds = false
            var hasAreas = false
            var hasManifest = false
            var declared = 0L
            for (e in zip.entries()) {
                val name = e.name
                TripFormat.checkSafeName(name)
                if (!seen.add(name.lowercase())) throw TripException(TripError.CORRUPT, "Duplicate entry $name")
                if (e.isDirectory) continue
                if (e.size > 0) declared += e.size
                if (declared > TripFormat.MAX_UNCOMPRESSED_BYTES) throw TripException(TripError.ZIP_BOMB, "Archive expands beyond its limit")
                when {
                    name == TripFormat.MANIFEST -> hasManifest = true
                    name == TripFormat.FINDS -> hasFinds = true
                    name == TripFormat.AREAS -> hasAreas = true
                    TripFormat.isSessionEntry(name) -> sessions += name
                    TripFormat.isSpectrumEntry(name) -> spectra += name
                    TripFormat.isPhotoEntry(name) -> photos += name
                    TripFormat.isVoiceEntry(name) -> voice += name
                    // Unknown but safe entries are ignored (forward compatibility); they are never read.
                }
            }
            if (!hasManifest) throw TripException(TripError.NOT_A_TRIP, "No manifest.json")
            if (sessions.size > TripFormat.MAX_SESSIONS) throw TripException(TripError.TOO_LARGE, "Too many sessions")
            val manifestEntry = zip.getEntry(TripFormat.MANIFEST)
            val manifestBytes = try {
                zip.getInputStream(manifestEntry).use { readBounded(it, TripFormat.MAX_MANIFEST_BYTES) }
            } catch (t: TripException) {
                throw t
            } catch (t: IOException) {
                throw TripException(TripError.CORRUPT, "manifest.json is damaged", t)
            }
            val manifest = parseManifest(manifestBytes.toString(Charsets.UTF_8))
            return TripArchive(zip, manifest, sessions.sorted(), spectra.sorted(), photos.sorted(), hasFinds, voice.sorted(), hasAreas)
        }

        private fun readBounded(input: java.io.InputStream, max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > max) throw TripException(TripError.ZIP_BOMB, "Manifest is too large")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        /** Parses a manifest; also used by the importer's content sniffing (manifest text only). */
        fun parseManifest(text: String): TripManifest {
            val m = try {
                JsonReader.parse(text) as? Map<*, *>
            } catch (e: ExportFormatException) {
                null
            } ?: throw TripException(TripError.NOT_A_TRIP, "manifest.json is not a JSON object")
            if (m["format"] != TripFormat.FORMAT) throw TripException(TripError.NOT_A_TRIP, "Not a FieldTick trip")
            val version = (m["formatVersion"] as? Double)?.toInt() ?: throw TripException(TripError.CORRUPT, "No formatVersion")
            if (version < 1 || version > TripFormat.VERSION) {
                throw TripException(TripError.UNSUPPORTED_VERSION, "Trip format version $version is not supported")
            }
            val uuid = TripFormat.normalizeUuid(m["tripUuid"] as? String) ?: throw TripException(TripError.CORRUPT, "Bad tripUuid")
            return TripManifest(
                formatVersion = version,
                appVersion = TripFormat.clean(m["appVersion"] as? String, 40),
                createdAtMs = (m["createdAtMs"] as? Double)?.toLong() ?: 0L,
                tripUuid = uuid,
                title = TripFormat.clean(m["title"] as? String, 120),
                author = TripFormat.clean(m["author"] as? String, 80),
                roundedToM = ((m["roundedToM"] as? Double)?.toInt() ?: 0).coerceIn(0, 100_000),
                sessionCount = (m["sessionCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                findCount = (m["findCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                photoCount = (m["photoCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                voiceNoteCount = (m["voiceNoteCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                spectrumCount = (m["spectrumCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                areaCount = (m["areaCount"] as? Double)?.toInt()?.coerceAtLeast(0) ?: 0,
                startMs = (m["startMs"] as? Double)?.toLong(),
                endMs = (m["endMs"] as? Double)?.toLong(),
            )
        }

        private fun corrupt(what: String): Nothing = throw TripException(TripError.CORRUPT, "$what has an unexpected structure")

        private fun plausibleMs(v: Double?): Long? = v?.takeIf { it.isFinite() && it > 0 && it < 4.0e12 }?.toLong()

        private fun uuidOrNull(v: Any?): String? = (v as? String)?.let { TripFormat.normalizeUuid(it) }

        private fun finiteOrNull(v: Any?): Double? = (v as? Double)?.takeIf { it.isFinite() }

        @Suppress("UNCHECKED_CAST")
        private fun column(root: Map<*, *>, name: String, n: Int): List<Any?>? {
            val c = root[name] ?: return null
            val list = c as? List<Any?> ?: corrupt("samples.$name")
            if (list.size != n) throw TripException(TripError.CORRUPT, "samples.$name has ${list.size} values, expected $n")
            return list
        }

        private fun doubles(root: Map<*, *>, name: String, n: Int, default: Double = Double.NaN): DoubleArray {
            val c = column(root, name, n) ?: return DoubleArray(n) { default }
            return DoubleArray(n) { i -> (c[i] as? Double)?.takeIf { it.isFinite() } ?: default }
        }

        internal fun parseTrack(o: Map<*, *>): TripTrack {
            val uuid = uuidOrNull(o["uuid"]) ?: throw TripException(TripError.CORRUPT, "Session without a valid uuid")
            val samples = o["samples"] as? Map<*, *> ?: corrupt("session samples")
            val wall = samples["wallMs"] as? List<*> ?: corrupt("samples.wallMs")
            if (wall.size > TripFormat.MAX_SAMPLES_PER_SESSION) throw TripException(TripError.TOO_LARGE, "Too many samples")
            val n = wall.size
            val wallMs = LongArray(n) { i -> plausibleMs(wall[i] as? Double) ?: throw TripException(TripError.CORRUPT, "Bad sample time") }
            val lat = doubles(samples, "lat", n)
            val lon = doubles(samples, "lon", n)
            for (i in 0 until n) {
                if (!(lat[i] in -90.0..90.0 && lon[i] in -180.0..180.0)) { lat[i] = Double.NaN; lon[i] = Double.NaN }
            }
            val start = plausibleMs(o["startMs"] as? Double) ?: wallMs.minOrNull() ?: throw TripException(TripError.CORRUPT, "Session without a start time")
            val end = plausibleMs(o["endMs"] as? Double) ?: wallMs.maxOrNull() ?: start
            val device = o["device"] as? Map<*, *>
            val bg = o["background"] as? Map<*, *>
            val stats = o["stats"] as? Map<*, *>
            return TripTrack(
                uuid = uuid,
                name = TripFormat.clean(o["name"] as? String, 200),
                note = TripFormat.clean(o["note"] as? String, 4000, multiline = true),
                startMs = start,
                endMs = maxOf(end, start),
                deviceModel = TripFormat.clean(device?.get("model") as? String, 60),
                deviceDriver = TripFormat.clean(device?.get("driver") as? String, 40).ifEmpty { "radiacode" },
                backgroundCps = finiteOrNull(bg?.get("cps")),
                backgroundMicroSvH = finiteOrNull(bg?.get("microSvH")),
                backgroundCapturedAtMs = plausibleMs(bg?.get("capturedAtMs") as? Double),
                maxDoseRate = finiteOrNull(stats?.get("maxDoseRateMicroSvH")) ?: 0.0,
                maxCps = finiteOrNull(stats?.get("maxCps")) ?: 0.0,
                sessionDoseMicroSv = finiteOrNull(stats?.get("doseMicroSv")) ?: 0.0,
                distanceM = finiteOrNull(stats?.get("distanceM")) ?: 0.0,
                wallMs = wallMs,
                cps = doubles(samples, "cps", n, 0.0),
                cpsErrPct = doubles(samples, "cpsErrPct", n, 0.0),
                doseRateMicroSvH = doubles(samples, "doseRateMicroSvH", n, 0.0),
                doseRateErrPct = doubles(samples, "doseRateErrPct", n, 0.0),
                lat = lat,
                lon = lon,
                accuracyM = doubles(samples, "accuracyM", n),
                altitudeM = doubles(samples, "altitudeM", n),
                author = TripFormat.clean(o["author"] as? String, 80),
            )
        }

        internal fun parseSpectrum(o: Map<*, *>): TripSpectrum {
            val uuid = uuidOrNull(o["uuid"]) ?: throw TripException(TripError.CORRUPT, "Spectrum without a valid uuid")
            val counts = o["counts"] as? List<*> ?: corrupt("spectrum counts")
            if (counts.isEmpty() || counts.size > TripFormat.MAX_CHANNELS) throw TripException(TripError.CORRUPT, "Bad channel count")
            val cal = o["calibration"] as? List<*> ?: corrupt("spectrum calibration")
            // Three coefficients, or four for a cubic calibration (files from before cubic support always have three).
            if (cal.size !in 3..4 || cal.any { (it as? Double)?.isFinite() != true }) throw TripException(TripError.CORRUPT, "Bad calibration")
            val start = plausibleMs(o["startMs"] as? Double) ?: throw TripException(TripError.CORRUPT, "Spectrum without a time")
            return TripSpectrum(
                uuid = uuid,
                findUuid = uuidOrNull(o["findUuid"]),
                sessionUuid = uuidOrNull(o["sessionUuid"]),
                name = TripFormat.clean(o["name"] as? String, 200),
                note = TripFormat.clean(o["note"] as? String, 4000, multiline = true),
                startMs = start,
                endMs = plausibleMs(o["endMs"] as? Double)?.coerceAtLeast(start) ?: start,
                realTimeS = finiteOrNull(o["realTimeS"])?.coerceAtLeast(0.0) ?: 0.0,
                liveTimeS = finiteOrNull(o["liveTimeS"])?.coerceAtLeast(0.0),
                a0 = cal[0] as Double, a1 = cal[1] as Double, a2 = cal[2] as Double,
                a3 = (cal.getOrNull(3) as? Double) ?: 0.0,
                calibration = (o["calibrationSource"] as? String)?.take(500)?.let(CalibrationFormats::parseProvenance),
                deviceModel = TripFormat.clean(o["deviceModel"] as? String, 60),
                counts = LongArray(counts.size) { i ->
                    val v = counts[i] as? Double
                    if (v == null || !v.isFinite() || v < 0 || v > 9.0e15) throw TripException(TripError.CORRUPT, "Bad count value")
                    v.toLong()
                },
            )
        }

        private fun parseRing(raw: Any?): List<TripPoint>? {
            val list = raw as? List<*> ?: return null
            if (list.size > TripFormat.MAX_AREA_RING_POINTS + 1) return null
            val pts = ArrayList<TripPoint>(list.size)
            for (c in list) {
                val xy = c as? List<*> ?: return null
                val lon = xy.getOrNull(0) as? Double ?: return null
                val lat = xy.getOrNull(1) as? Double ?: return null
                if (!(lon.isFinite() && lat.isFinite() && lon in -180.0..180.0 && lat in -90.0..90.0)) return null
                pts += TripPoint(lat, lon)
            }
            if (pts.size > 1 && pts.first() == pts.last()) pts.removeAt(pts.lastIndex)
            return pts.takeIf { it.size >= 3 }
        }

        private fun parseArea(feature: Map<*, *>): TripArea? {
            val geometry = feature["geometry"] as? Map<*, *> ?: return null
            if (geometry["type"] != "Polygon") return null
            val rings = geometry["coordinates"] as? List<*> ?: return null
            if (rings.isEmpty() || rings.size > TripFormat.MAX_AREA_HOLES + 1) return null
            val outer = parseRing(rings[0]) ?: return null
            val holes = rings.drop(1).mapNotNull { parseRing(it) }
            val p = feature["properties"] as? Map<*, *>
            return TripArea(
                name = TripFormat.clean(p?.get("name") as? String, 80),
                outer = outer,
                holes = holes,
                circle = p?.get("kind") == "circle",
            )
        }

        private fun parseFind(feature: Map<*, *>, availablePhotos: Set<String>, availableVoice: Set<String>): TripFind? {
            val p = feature["properties"] as? Map<*, *> ?: return null
            val uuid = uuidOrNull(p["uuid"]) ?: return null
            var lat = Double.NaN
            var lon = Double.NaN
            val coords = (feature["geometry"] as? Map<*, *>)?.takeIf { it["type"] == "Point" }?.get("coordinates") as? List<*>
            if (coords != null && coords.size >= 2) {
                val x = coords[0] as? Double
                val y = coords[1] as? Double
                if (x != null && y != null && x.isFinite() && y.isFinite() && x in -180.0..180.0 && y in -90.0..90.0) {
                    lon = x; lat = y
                }
            }
            val wall = plausibleMs(p["timeMs"] as? Double) ?: return null
            val rock = (p["rock"] as? Map<*, *>)?.let { r ->
                TripRock(
                    score = finiteOrNull(r["score"]), netCps = finiteOrNull(r["netCps"]),
                    contactMicroSvH = finiteOrNull(r["contactMicroSvH"]), ratio = finiteOrNull(r["ratio"]),
                    settled = r["settled"] as? Boolean,
                    isotopeHint = (r["isotopeHint"] as? String)?.let { TripFormat.clean(it, 40) }?.ifEmpty { null },
                    geometry = (r["geometry"] as? String)?.let { TripFormat.clean(it, 40) }?.ifEmpty { null },
                )
            }
            return TripFind(
                uuid = uuid,
                sessionUuid = uuidOrNull(p["sessionUuid"]),
                name = TripFormat.clean(p["name"] as? String, 200),
                note = TripFormat.clean(p["note"] as? String, 4000, multiline = true),
                wallMs = wall,
                lat = lat,
                lon = lon,
                accuracyM = finiteOrNull(p["accuracyM"]),
                doseRateMicroSvH = finiteOrNull(p["doseRateMicroSvH"]) ?: 0.0,
                cps = finiteOrNull(p["cps"]) ?: 0.0,
                ratio = finiteOrNull(p["ratioBackground"]),
                deviceModel = (p["deviceModel"] as? String)?.let { TripFormat.clean(it, 60) }?.ifEmpty { null },
                photos = (p["photos"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.takeIf { n -> n in availablePhotos } },
                voiceNotes = (p["voiceNotes"] as? List<*>).orEmpty().mapNotNull { v ->
                    val o = v as? Map<*, *> ?: return@mapNotNull null
                    val entry = (o["entry"] as? String)?.takeIf { it in availableVoice } ?: return@mapNotNull null
                    TripVoiceRef(
                        entry = entry,
                        label = TripFormat.clean(o["name"] as? String, 80),
                        durationMs = (finiteOrNull(o["durationMs"])?.toLong() ?: 0L).coerceIn(0L, 24L * 3_600_000L),
                        createdMs = plausibleMs(o["createdMs"] as? Double) ?: 0L,
                    )
                }.take(TripFormat.MAX_VOICE_NOTES_PER_FIND),
                spectrumUuid = uuidOrNull(p["spectrumUuid"]),
                rock = rock,
                author = TripFormat.clean(p["author"] as? String, 80),
            )
        }
    }
}
