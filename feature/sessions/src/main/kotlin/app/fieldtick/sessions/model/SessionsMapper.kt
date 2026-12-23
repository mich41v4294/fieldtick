package app.fieldtick.sessions.model

import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SessionSummary
import app.fieldtick.export.ExportFind
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.format.SessionFormat
import org.json.JSONObject

/**
 * Maps `:core:data` entities to the UI models. Pure (aside from `org.json`), so the integration
 * layer can call it inside `Flow.map {}`.
 */
object SessionsMapper {

    fun sessionItem(s: SessionSummary, alarms: AlarmConfig = AlarmConfig()): SessionListItem = s.session.let { x ->
        SessionListItem(
            id = x.id,
            name = x.name,
            note = x.note,
            startWallMs = x.startWallMs,
            endWallMs = x.endWallMs,
            deviceModel = SessionFormat.shortModel(x.deviceModel, x.deviceSerial).orEmpty(),
            deviceSerial = x.deviceSerial,
            maxDoseRate = x.maxDoseRate,
            maxCps = x.maxCps,
            backgroundMicroSvH = x.backgroundMicroSvH,
            sessionDoseMicroSv = x.sessionDoseMicroSv,
            distanceM = x.distanceM,
            findCount = s.findCount,
            eventCount = s.eventCount,
            sampleCount = x.sampleCount,
            isPrivate = x.isPrivate,
            level = levelOf(x.maxDoseRate, x.backgroundMicroSvH, alarms),
        )
    }

    fun header(x: Session, alarms: AlarmConfig = AlarmConfig()): SessionHeader = SessionHeader(
        id = x.id,
        name = x.name,
        note = x.note,
        startWallMs = x.startWallMs,
        endWallMs = x.endWallMs,
        deviceModel = SessionFormat.shortModel(x.deviceModel, x.deviceSerial).orEmpty(),
        deviceSerial = x.deviceSerial,
        firmware = x.firmware,
        backgroundMicroSvH = x.backgroundMicroSvH,
        backgroundCps = x.backgroundCps,
        maxDoseRate = x.maxDoseRate,
        maxCps = x.maxCps,
        sessionDoseMicroSv = x.sessionDoseMicroSv,
        distanceM = x.distanceM,
        sampleCount = x.sampleCount,
        isPrivate = x.isPrivate,
        level = levelOf(x.maxDoseRate, x.backgroundMicroSvH, alarms),
    )

    /** Severity of a dose rate on the user's ladder; the ratio counts only when a background is known. */
    fun levelOf(doseRate: Double, backgroundMicroSvH: Double?, alarms: AlarmConfig = AlarmConfig()): AlarmLevel {
        val ratio = backgroundMicroSvH?.takeIf { it > 0 }?.let { doseRate / it }
        return FindCard.levelFor(doseRate, ratio, alarms)
    }

    /**
     * Device-normalised view of a stored rock measurement.
     *
     * The entity stores net cps ± σ and the detector sensitivity; dividing by `cpsPerMicroSvH`
     * gives net µSv/h ± σ that compare fairly between an RC-110 (~77 cps per µSv/h) and an
     * RC-103 (~30). `backgroundCps > 0` stands in for "background known", like `RockRanking.rank`.
     */
    fun rock(r: RockMeasurement, findName: String? = null, findPhoto: PhotoRef? = null): RockUi {
        val k = r.cpsPerMicroSvH.takeIf { it.isFinite() && it > 0 } ?: DEFAULT_CPS_PER_USVH
        val ratioSigma = if (r.backgroundCps > 0 && r.grossCps > 0 && r.ratio.isFinite()) {
            // Approximation: the entity stores only σ(net) = √(σg² + σb²), not σg and σb separately.
            r.ratio * (r.netCpsSigma / r.grossCps)
        } else {
            null
        }
        return RockUi(
            id = r.id,
            findId = r.findId,
            wallMs = r.wallMs,
            durationS = r.durationS,
            netMicroSvH = r.netCps / k,
            netMicroSvHSigma = r.netCpsSigma / k,
            grossCps = r.grossCps,
            netCps = r.netCps,
            netCpsSigma = r.netCpsSigma,
            backgroundCps = r.backgroundCps,
            ratio = r.ratio.takeIf { r.backgroundCps > 0 && it.isFinite() && it > 0 },
            ratioSigma = ratioSigma,
            contactMicroSvH = r.contactMicroSvH,
            deviceModel = SessionFormat.shortModel(r.deviceModel, r.deviceSerial).orEmpty(),
            deviceSerial = r.deviceSerial,
            cpsPerMicroSvH = k,
            settled = r.settled,
            score = r.score,
            findName = findName,
            findPhoto = findPhoto,
        )
    }

    /**
     * A find for the UI. [photoPath] resolves stored photo names (use `FileStore.photoFile(name).absolutePath`).
     * The device comes from the rock measurement or, failing that, from [session].
     */
    fun find(
        f: FindWithRock,
        photoPath: (String) -> String,
        session: Session? = null,
        alarms: AlarmConfig = AlarmConfig(),
        observer: String? = null,
    ): FindItem {
        val x: Find = f.find
        val rock = f.rock?.let { rock(it, x.name) }
        val model = rock?.deviceModel?.takeIf { it.isNotBlank() }
            ?: SessionFormat.shortModel(session?.deviceModel, session?.deviceSerial).orEmpty()
        return FindItem(
            id = x.id,
            uuid = x.uuid,
            name = x.name,
            note = x.note,
            wallMs = x.wallMs,
            lat = x.lat,
            lon = x.lon,
            accuracyM = x.accuracyM,
            peakDoseRate = x.peakDoseRate,
            peakCps = x.peakCps,
            ratio = x.ratio,
            photos = x.photoPaths.map { PhotoRef(photoPath(it)) },
            rock = rock,
            isPrivate = x.isPrivate,
            sharedAt = x.sharedAt,
            deviceModel = model,
            deviceSerial = rock?.deviceSerial?.takeIf { it.isNotBlank() } ?: session?.deviceSerial.orEmpty(),
            observer = observer,
            sessionId = x.sessionId,
            sessionName = session?.name,
            spectrumId = x.spectrumId,
            level = FindCard.levelFor(x.peakDoseRate, x.ratio, alarms),
        )
    }

    /** Timeline entry for a stored event. Payloads are small JSON objects by convention; unknown shapes are ignored. */
    fun event(e: SessionEvent): TimelineEvent {
        val json = runCatching { if (e.payload.trimStart().startsWith("{")) JSONObject(e.payload) else null }.getOrNull()
        fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            json?.optString(k)?.takeIf { json.has(k) && it.isNotBlank() && it != "null" }
        }
        fun num(vararg keys: String): Double? = keys.firstNotNullOfOrNull { k ->
            json?.takeIf { it.has(k) }?.optDouble(k)?.takeIf { it.isFinite() }
        }
        val kind = when (e.kind) {
            EventKinds.ALARM -> if (str("type", "kind", "rule")?.contains("hotspot", ignoreCase = true) == true) TimelineKind.HOTSPOT else TimelineKind.ALARM
            EventKinds.ALARM_CLEARED -> TimelineKind.ALARM_CLEARED
            EventKinds.CONNECTED -> TimelineKind.CONNECTED
            EventKinds.DISCONNECTED -> TimelineKind.DISCONNECTED
            EventKinds.BACKGROUND_CAPTURED -> TimelineKind.BACKGROUND
            EventKinds.FIND -> TimelineKind.FIND
            EventKinds.NOTE -> TimelineKind.NOTE
            EventKinds.RECOVERED -> TimelineKind.RECOVERED
            "hotspot" -> TimelineKind.HOTSPOT
            "rock" -> TimelineKind.ROCK
            else -> TimelineKind.OTHER
        }
        val findId = json?.takeIf { it.has("findId") }?.optLong("findId")?.takeIf { it > 0 }
        return TimelineEvent(
            id = e.id,
            wallMs = e.wallMs,
            kind = kind,
            level = e.level,
            detail = str("message", "text", "label", "reason", "name", "note") ?: if (kind == TimelineKind.OTHER) e.kind else null,
            doseRate = num("doseRate", "doseRateMicroSvH", "microSvH", "value"),
            findId = findId,
        )
    }

    /** The find as the export/share helpers want it (missing position → NaN, which they skip). */
    fun exportFind(f: FindItem): ExportFind = ExportFind(
        name = f.name,
        wallMs = f.wallMs,
        lat = f.lat ?: Double.NaN,
        lon = f.lon ?: Double.NaN,
        doseRateMicroSvH = f.peakDoseRate,
        cps = f.peakCps.takeIf { it > 0 },
        ratio = f.ratio,
        note = f.note,
        photoFileName = f.coverPhoto?.name,
        accuracyM = f.accuracyM?.toDouble(),
        altitudeM = f.altitudeM,
        device = f.deviceSerial.ifBlank { f.deviceModel }.ifBlank { null },
    )

    /** RC-110 Cs-137 sensitivity, used only when a stored measurement lacks one. */
    const val DEFAULT_CPS_PER_USVH = 77.0
}
