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
import app.fieldtick.model.TransportKind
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
            originLabel = x.originLabel,
            groupOutingId = x.groupOutingId,
        )
    }

    fun header(x: Session, alarms: AlarmConfig = AlarmConfig(), transport: TransportKind? = null): SessionHeader = SessionHeader(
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
        transport = transport ?: inferTransport(x.deviceDriver),
        originLabel = x.originLabel,
        groupOutingId = x.groupOutingId,
    )

    /** Best-effort transport inference from driver id when no explicit CONNECTED event payload is present. */
    fun inferTransport(deviceDriver: String?): TransportKind? = when (deviceDriver?.lowercase()) {
        "audio-input" -> TransportKind.AUDIO
        "simulator" -> TransportKind.SIMULATOR
        "radiacode", "raysid", "atom", "bgeigie", "multigeiger", "kc761", "scinticore" -> TransportKind.BLE
        else -> null
    }

    /**
     * The transport recorded in the session's CONNECTED event (its payload carries the actual
     * [TransportKind.name]) — the only place the link family is recorded for dual-transport
     * drivers (e.g. ScintiCore WIM BLE vs DPU UART, or RadiaCode USB). The newest CONNECTED event
     * wins (a reconnect may switch transports). Null when no event or field is present: callers
     * then fall back to [inferTransport], which cannot distinguish the link family.
     */
    fun transportFromEvents(events: List<SessionEvent>): TransportKind? {
        for (e in events.asReversed()) {
            if (e.kind != EventKinds.CONNECTED) continue
            val json = runCatching { if (e.payload.trimStart().startsWith("{")) JSONObject(e.payload) else null }.getOrNull() ?: continue
            val name = json.optString("transport").takeIf { it.isNotBlank() && it != "null" } ?: continue
            return TransportKind.entries.firstOrNull { it.name == name }
        }
        return null
    }

    /** Severity of a dose rate on the user's ladder; the ratio counts only when a background is known. */
    fun levelOf(doseRate: Double, backgroundMicroSvH: Double?, alarms: AlarmConfig = AlarmConfig()): AlarmLevel {
        val ratio = backgroundMicroSvH?.takeIf { it > 0 }?.let { doseRate / it }
        return FindCard.levelFor(doseRate, ratio, alarms)
    }

    /**
     * Device-normalised view of a stored rock measurement.
     *
     * Net µSv/h is the stored [RockMeasurement.score] (= `RockResult.score.netMicroSvH` from
     * :core:signal: the device's energy-compensated dose rate minus background), so the UI, the SQL
     * ordering and the live rock screen agree. Its σ scales the stored net-cps σ by the same factor.
     * Only when the score is unusable does it fall back to `netCps / cpsPerMicroSvH` (Cs-137 equivalent).
     * "Background known" is the stored [RockMeasurement.backgroundKnown] (schema v2; migrated rows derive it).
     */
    fun rock(r: RockMeasurement, findName: String? = null, findPhoto: PhotoRef? = null): RockUi {
        val k = r.cpsPerMicroSvH.takeIf { it.isFinite() && it > 0 } ?: DEFAULT_CPS_PER_USVH
        val scoreOk = r.score.isFinite()
        val net = if (scoreOk) r.score else r.netCps / k
        val netSigma = if (scoreOk && r.netCps.isFinite() && r.netCps > 0 && r.score > 0) {
            r.netCpsSigma * (r.score / r.netCps)
        } else {
            r.netCpsSigma / k
        }
        val bgKnown = r.backgroundKnown && r.backgroundCps > 0
        val ratioSigma = if (bgKnown && r.ratio.isFinite() && r.netCpsSigma.isFinite()) {
            // σ(ratio) = ratio·√((σg/g)² + (σb/b)²) ≤ ratio·σnet/b (σnet² = σg² + σb², g ≥ b): conservative,
            // because only σnet is stored.
            r.ratio * (r.netCpsSigma / r.backgroundCps)
        } else {
            null
        }
        return RockUi(
            id = r.id,
            findId = r.findId,
            wallMs = r.wallMs,
            durationS = r.durationS,
            netMicroSvH = net,
            netMicroSvHSigma = netSigma.takeIf { it.isFinite() && it >= 0 } ?: 0.0,
            grossCps = r.grossCps,
            netCps = r.netCps,
            netCpsSigma = r.netCpsSigma,
            backgroundCps = r.backgroundCps,
            ratio = r.ratio.takeIf { bgKnown && it.isFinite() && it > 0 },
            ratioSigma = ratioSigma,
            contactMicroSvH = r.contactMicroSvH,
            deviceModel = SessionFormat.shortModel(r.deviceModel, r.deviceSerial).orEmpty(),
            deviceSerial = r.deviceSerial,
            cpsPerMicroSvH = k,
            settled = r.settled,
            score = r.score,
            findName = findName,
            findPhoto = findPhoto,
            backgroundKnown = r.backgroundKnown,
            protocolVersion = r.protocolVersion,
            compliant = r.compliant && r.protocolVersion != null,
            geometry = r.geometry,
            isotopeHint = r.isotopeHint,
            hintConfidence = r.hintConfidence,
        )
    }

    /**
     * A find for the UI. [photoPath] resolves stored photo names (use `FileStore.photoFile(name).absolutePath`).
     * The device comes from the rock measurement or, failing that, from [session]. [transport] is the
     * transport recorded in the session's CONNECTED event ([transportFromEvents]); null falls back to
     * [inferTransport].
     */
    fun find(
        f: FindWithRock,
        photoPath: (String) -> String,
        session: Session? = null,
        alarms: AlarmConfig = AlarmConfig(),
        transport: TransportKind? = null,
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
            shareWithGroup = x.shareWithGroup,
            sharedAt = x.sharedAt,
            deviceModel = model,
            deviceSerial = rock?.deviceSerial?.takeIf { it.isNotBlank() } ?: session?.deviceSerial.orEmpty(),
            deviceFirmware = session?.firmware?.trim().orEmpty(),
            observer = observer,
            sessionId = x.sessionId,
            sessionName = session?.name,
            spectrumId = x.spectrumId,
            level = FindCard.levelFor(x.peakDoseRate, x.ratio, alarms),
            transport = transport ?: inferTransport(session?.deviceDriver),
            originLabel = x.originLabel,
        )
    }

    /**
     * The timeline of a session: stored events without the bookkeeping ones. Two alarm kinds (dose rate and relative, say) that
     * clear in the same moment are stored as one event each; shown alike, they read as one clear listed twice (G-9), so a clear
     * that repeats the one just before it (same time within a second, same dose rate and text) is shown once.
     */
    fun timeline(events: List<SessionEvent>): List<TimelineEvent> {
        val out = ArrayList<TimelineEvent>()
        for (e in events.map(::event)) {
            if (e.kind == TimelineKind.HIDDEN) continue
            val prev = out.lastOrNull()
            if (e.kind == TimelineKind.ALARM_CLEARED && prev != null && prev.kind == TimelineKind.ALARM_CLEARED &&
                kotlin.math.abs(e.wallMs - prev.wallMs) <= 1_000 && e.doseRate == prev.doseRate && e.detail == prev.detail
            ) continue
            out += e
        }
        return out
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
            EventKinds.RESUMED -> TimelineKind.RESUMED
            "hotspot", EventKinds.DRIVE_HOTSPOT -> TimelineKind.HOTSPOT
            "rock" -> TimelineKind.ROCK
            "device_event" -> TimelineKind.DEVICE_EVENT
            "alarm_ack" -> TimelineKind.ACK
            EventKinds.DRIVE -> TimelineKind.DRIVE
            EventKinds.REVISIT -> TimelineKind.REVISIT
            EventKinds.IMPORTED -> TimelineKind.IMPORTED
            EventKinds.PEAK_ESTIMATE -> TimelineKind.PEAK
            "device_dose" -> TimelineKind.HIDDEN
            else -> TimelineKind.OTHER
        }
        val findId = json?.takeIf { it.has("findId") }?.optLong("findId")?.takeIf { it > 0 }
        return TimelineEvent(
            id = e.id,
            wallMs = e.wallMs,
            kind = kind,
            level = e.level,
            // Raw event keys are never shown: unknown kinds render as the generic "Event".
            detail = if (kind == TimelineKind.DEVICE_EVENT) str("name") else str("message", "text", "label", "reason", "name", "note") ?: if (kind == TimelineKind.ALARM) str("device") else null,
            doseRate = num("doseRate", "doseRateMicroSvH", "microSvH", "value"),
            findId = findId,
            peak = if (kind == TimelineKind.PEAK) {
                val lat = num("lat")
                val lon = num("lon")
                if (lat != null && lon != null) PeakPoint(lat, lon, num("radiusM") ?: 0.0) else null
            } else null,
        )
    }

    /** The find as the export/share helpers want it (missing position → NaN, which they skip). */
    fun exportFind(f: FindItem): ExportFind = ExportFind(
        name = f.name,
        wallMs = f.wallMs,
        lat = if (f.hasLocation) f.lat!! else Double.NaN,
        lon = if (f.hasLocation) f.lon!! else Double.NaN,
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
