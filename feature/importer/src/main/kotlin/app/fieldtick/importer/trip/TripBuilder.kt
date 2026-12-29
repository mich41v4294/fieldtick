package app.fieldtick.importer.trip

import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.calibrationProvenance
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.export.RadiaCodeNames
import app.fieldtick.export.TripArea
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripFind
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripPhoto
import app.fieldtick.export.TripPrivacy
import app.fieldtick.export.TripRock
import app.fieldtick.export.TripSpectrum
import app.fieldtick.export.TripTrack
import app.fieldtick.export.TripVoiceNote
import app.fieldtick.export.TripVoiceRef
import java.util.UUID

/** One session to share, with everything that belongs to it. */
class TripSource(
    val session: Session,
    val samples: List<SamplePoint>,
    val finds: List<FindWithRock>,
    /** Spectra by id (the ones linked from [finds]); loaded by the caller only when spectra are shared. */
    val spectra: Map<Long, SpectrumSnapshot> = emptyMap(),
    /** Voice notes by find id; loaded by the caller only when voice notes are shared. */
    val voiceNotes: Map<Long, List<VoiceNote>> = emptyMap(),
    /**
     * Set when the start and end were trimmed for the share ([TripTrim]): [samples] and [finds] are already the kept part, and
     * the track's times and statistics are these instead of the session's stored ones. Null = the whole walk.
     */
    val trimmed: app.fieldtick.export.TrimStats? = null,
)

/** What the user chose in the "Share trip" sheet. */
data class TripBuildOptions(
    val title: String,
    /** Optional display name of the sender; blank = none. */
    val author: String = "",
    val includePhotos: Boolean = false,
    val includeSpectra: Boolean = true,
    /** Off by default like photos. Never with rounded positions: a spoken note may name the exact spot. */
    val includeVoiceNotes: Boolean = false,
    /** 0 = exact positions; otherwise snap to a grid of this many metres (and drop notes and altitude). */
    val roundMeters: Int = 0,
    val appVersion: String = "",
    val createdAtMs: Long,
)

/** Supplies the (already downscaled, metadata-free) JPEG bytes of a stored photo, or null when unavailable. */
fun interface TripPhotoSource {
    fun load(photoName: String): ByteArray?
}

/** Supplies the bytes of a stored voice note (`.m4a`), or null when the file is gone. */
fun interface TripVoiceSource {
    fun load(fileName: String): ByteArray?
}

/**
 * Maps the user's records to a [TripContent] (what `TripWriter` writes). Pure Kotlin: no device identifiers are
 * copied (only the public model name), spectra are never exported as backgrounds, and with [TripBuildOptions.roundMeters]
 * positions are snapped, notes dropped and altitude removed (see `TripPrivacy`).
 *
 * Finds are included whatever their private flag says: choosing sessions to share is the explicit act, and the
 * sheet says so. The importing side stores everything private again.
 */
object TripBuilder {
    /** Same selection of sessions always gives the same trip id, so a friend re-importing a re-share dedupes. */
    fun tripUuid(sessionUuids: Collection<String>): String =
        UUID.nameUUIDFromBytes(("fieldtick-trip:" + sessionUuids.sorted().joinToString(",")).toByteArray()).toString()

    /**
     * The saved areas the [sources] were walked in: an area counts when at least [MIN_AREA_HITS] fixes of the shared sessions lie
     * inside it (holes excluded). Fixes are looked at on a stride so a long session costs at most [MAX_FIXES_PER_SESSION] tests.
     */
    fun areasUsedBy(areas: List<TripArea>, sources: List<TripSource>): List<TripArea> {
        if (areas.isEmpty()) return emptyList()
        val fixes = ArrayList<DoubleArray>()
        for (src in sources) {
            val withFix = src.samples.filter { it.lat != null && it.lon != null && it.lat!!.isFinite() && it.lon!!.isFinite() }
            val stride = maxOf(1, withFix.size / MAX_FIXES_PER_SESSION)
            for (i in withFix.indices step stride) fixes += doubleArrayOf(withFix[i].lat!!, withFix[i].lon!!)
        }
        return areas.filter { a ->
            val minLat = a.outer.minOf { it.lat }; val maxLat = a.outer.maxOf { it.lat }
            val minLon = a.outer.minOf { it.lon }; val maxLon = a.outer.maxOf { it.lon }
            var hits = 0
            for (f in fixes) {
                if (f[0] < minLat || f[0] > maxLat || f[1] < minLon || f[1] > maxLon) continue
                if (inside(a, f[0], f[1]) && ++hits >= MIN_AREA_HITS) return@filter true
            }
            false
        }
    }

    private fun inside(a: TripArea, lat: Double, lon: Double): Boolean {
        fun ring(r: List<app.fieldtick.export.TripPoint>): Boolean {
            var odd = false
            var j = r.lastIndex
            for (i in r.indices) {
                val pi = r[i]; val pj = r[j]
                if ((pi.lat > lat) != (pj.lat > lat) && lon < (pj.lon - pi.lon) * (lat - pi.lat) / (pj.lat - pi.lat) + pi.lon) odd = !odd
                j = i
            }
            return odd
        }
        return ring(a.outer) && a.holes.none(::ring)
    }

    fun build(
        sources: List<TripSource>,
        options: TripBuildOptions,
        photos: TripPhotoSource? = null,
        voice: TripVoiceSource? = null,
        /** Saved areas to include (already chosen with [areasUsedBy]); positions are rounded like everything else. */
        areas: List<TripArea> = emptyList(),
    ): TripContent {
        val tracks = ArrayList<TripTrack>()
        val finds = ArrayList<TripFind>()
        val spectra = LinkedHashMap<String, TripSpectrum>()
        val photoEntries = ArrayList<TripPhoto>()
        val voiceEntries = ArrayList<TripVoiceNote>()
        val seenFinds = HashSet<String>()
        for (src in sources.sortedBy { it.session.startWallMs }) {
            val s = src.session
            val model = publicModel(s.deviceModel, s.deviceSerial)
            tracks += TripPrivacy.round(track(s, src.samples, model, src.trimmed), options.roundMeters)
            for (fw in src.finds) {
                val f = fw.find
                if (!seenFinds.add(f.uuid)) continue
                val photoNames = ArrayList<String>()
                if (options.includePhotos && photos != null) {
                    f.photoPaths.take(MAX_PHOTOS_PER_FIND).forEachIndexed { i, name ->
                        val entry = TripFormat.photoEntry(f.uuid, i)
                        photoNames += entry
                        photoEntries += TripPhoto(entry) { photos.load(name) }
                    }
                }
                val voiceRefs = ArrayList<TripVoiceRef>()
                if (options.includeVoiceNotes && options.roundMeters <= 0 && voice != null) {
                    src.voiceNotes[f.id].orEmpty().take(TripFormat.MAX_VOICE_NOTES_PER_FIND).forEachIndexed { i, note ->
                        val entry = TripFormat.voiceEntry(f.uuid, i)
                        voiceRefs += TripVoiceRef(entry, note.label, note.durationMs, note.createdAtWallMs)
                        voiceEntries += TripVoiceNote(entry) { voice.load(note.fileName) }
                    }
                }
                val spectrum = if (options.includeSpectra) f.spectrumId?.let { src.spectra[it] } else null
                if (spectrum != null && !spectrum.isBackground) {
                    spectra.putIfAbsent(spectrum.uuid, tripSpectrum(spectrum, f.uuid, s.uuid, model, keepNote = options.roundMeters <= 0))
                }
                finds += TripPrivacy.round(
                    TripFind(
                        uuid = f.uuid,
                        sessionUuid = s.uuid,
                        name = f.name,
                        note = f.note,
                        wallMs = f.wallMs,
                        lat = f.lat?.takeIf { f.lon != null && it.isFinite() } ?: Double.NaN,
                        lon = f.lon?.takeIf { f.lat != null && it.isFinite() } ?: Double.NaN,
                        accuracyM = f.accuracyM?.toDouble()?.takeIf { it.isFinite() },
                        doseRateMicroSvH = f.peakDoseRate.finiteOr(0.0),
                        cps = f.peakCps.finiteOr(0.0),
                        ratio = f.ratio?.takeIf { it.isFinite() },
                        deviceModel = model.ifBlank { null },
                        photos = photoNames,
                        voiceNotes = voiceRefs,
                        spectrumUuid = spectrum?.takeIf { !it.isBackground }?.uuid,
                        rock = fw.rock?.let { r ->
                            TripRock(
                                score = r.score.takeIf { it.isFinite() }, netCps = r.netCps.takeIf { it.isFinite() },
                                contactMicroSvH = r.contactMicroSvH.takeIf { it.isFinite() }, ratio = r.ratio.takeIf { it.isFinite() && r.backgroundKnown },
                                settled = r.settled, isotopeHint = r.isotopeHint, geometry = r.geometry,
                            )
                        },
                    ),
                    options.roundMeters,
                )
            }
        }
        // A find that links a spectrum must keep that link only when the spectrum is in the file.
        val spectrumUuids = spectra.keys
        val cleanFinds = finds.map { if (it.spectrumUuid != null && it.spectrumUuid !in spectrumUuids) it.copy(spectrumUuid = null) else it }
        return TripContent(
            tripUuid = tripUuid(sources.map { it.session.uuid }),
            title = options.title.trim().take(120),
            author = options.author.trim().take(80),
            appVersion = options.appVersion,
            createdAtMs = options.createdAtMs,
            roundedToM = options.roundMeters.coerceAtLeast(0),
            tracks = tracks,
            finds = cleanFinds,
            spectra = spectra.values.toList(),
            photos = photoEntries,
            voiceNotes = voiceEntries,
            areas = areas.mapNotNull { TripPrivacy.round(it, options.roundMeters)?.let { a -> a.copy(name = a.name.trim().take(80)) } },
        )
    }

    private fun track(s: Session, samples: List<SamplePoint>, model: String, trimmed: app.fieldtick.export.TrimStats? = null): TripTrack {
        val sorted = samples.sortedBy { it.wallMs }
        val n = sorted.size
        fun d(f: (SamplePoint) -> Double?) = DoubleArray(n) { i -> f(sorted[i])?.takeIf { it.isFinite() } ?: Double.NaN }
        val lat = DoubleArray(n) { Double.NaN }
        val lon = DoubleArray(n) { Double.NaN }
        for (i in 0 until n) {
            val la = sorted[i].lat
            val lo = sorted[i].lon
            if (la != null && lo != null && la.isFinite() && lo.isFinite() && la in -90.0..90.0 && lo in -180.0..180.0 && !(la == 0.0 && lo == 0.0)) {
                lat[i] = la; lon[i] = lo
            }
        }
        val end = s.endWallMs ?: sorted.lastOrNull()?.wallMs ?: s.startWallMs
        // A trimmed walk starts and ends where the kept part does (real times), with its statistics recomputed.
        val startMs = trimmed?.firstMs ?: s.startWallMs
        return TripTrack(
            uuid = s.uuid,
            name = s.name,
            note = s.note,
            startMs = startMs,
            endMs = maxOf(trimmed?.lastMs ?: end, startMs),
            deviceModel = model,
            deviceDriver = s.deviceDriver,
            backgroundCps = s.backgroundCps?.takeIf { it.isFinite() },
            backgroundMicroSvH = s.backgroundMicroSvH?.takeIf { it.isFinite() },
            backgroundCapturedAtMs = s.backgroundCapturedAt,
            maxDoseRate = (trimmed?.maxDoseRate ?: s.maxDoseRate).finiteOr(0.0),
            maxCps = (trimmed?.maxCps ?: s.maxCps).finiteOr(0.0),
            sessionDoseMicroSv = (trimmed?.doseMicroSv ?: s.sessionDoseMicroSv).finiteOr(0.0),
            distanceM = (trimmed?.distanceM ?: s.distanceM).finiteOr(0.0),
            wallMs = LongArray(n) { sorted[it].wallMs },
            cps = d { it.cps }.also { a -> for (i in a.indices) if (a[i].isNaN()) a[i] = 0.0 },
            cpsErrPct = d { it.cpsErrPct }.also { a -> for (i in a.indices) if (a[i].isNaN()) a[i] = 0.0 },
            doseRateMicroSvH = d { it.doseRateMicroSvH }.also { a -> for (i in a.indices) if (a[i].isNaN()) a[i] = 0.0 },
            doseRateErrPct = d { it.doseRateErrPct }.also { a -> for (i in a.indices) if (a[i].isNaN()) a[i] = 0.0 },
            lat = lat,
            lon = lon,
            accuracyM = d { it.accuracyM?.toDouble() },
            altitudeM = d { it.altitudeM },
        )
    }

    private fun tripSpectrum(s: SpectrumSnapshot, findUuid: String, sessionUuid: String, model: String, keepNote: Boolean) = TripSpectrum(
        uuid = s.uuid,
        findUuid = findUuid,
        sessionUuid = sessionUuid,
        name = s.name,
        // A note may describe the exact spot: like finds and sessions, rounded exports leave it out.
        note = if (keepNote) s.note else "",
        startMs = s.startWallMs,
        endMs = s.endWallMs,
        realTimeS = s.realTimeS,
        liveTimeS = s.liveTimeS,
        a0 = s.a0, a1 = s.a1, a2 = s.a2,
        deviceModel = model,
        counts = s.counts,
        a3 = s.a3,
        // Which calibration the coefficients are (detector's own or in-app, version, stale), but not the detector's own
        // coefficients or the record id: like the serial, they would tie shared trips to one unit.
        calibration = s.calibrationProvenance?.copy(inAppId = null, deviceCoefficients = null),
    )

    /** The public model name: never a serial, never a MAC, never an empty marker. */
    internal fun publicModel(model: String, serial: String): String {
        val m = model.trim()
        if (m.isEmpty() || (serial.isNotBlank() && m.equals(serial.trim(), ignoreCase = true))) return ""
        return RadiaCodeNames.publicDevice(m).orEmpty()
    }

    private fun Double.finiteOr(d: Double) = if (isFinite()) this else d

    private const val MAX_PHOTOS_PER_FIND = 12
    private const val MIN_AREA_HITS = 5
    private const val MAX_FIXES_PER_SESSION = 3_000
}
