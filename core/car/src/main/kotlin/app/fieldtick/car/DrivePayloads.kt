package app.fieldtick.car

import java.util.Locale

/**
 * The small flat JSON payloads of the drive session events (`drive`, `drive_hotspot`, `revisit`), written and read
 * here so the app, the exports and a restart agree. Numbers use a dot (Locale.ROOT). Unknown keys are ignored.
 */
object DrivePayloads {
    fun driveStart(params: CarParams): String = String.format(
        Locale.ROOT, "{\"v\":1,\"binDistanceM\":%.0f,\"tooFastKmh\":%.0f}", params.binDistanceM, params.tooFastKmh,
    )

    fun hotspot(h: RoadHotspot): String = String.format(
        Locale.ROOT,
        "{\"seq\":%d,\"startMs\":%d,\"endMs\":%d,\"lat\":%.7f,\"lon\":%.7f,\"speedKmh\":%.1f,\"doseUSvH\":%.4f,\"cps\":%.2f," +
            "\"ratio\":%.2f,\"sigma\":%.1f,\"lengthM\":%.0f,\"tooFast\":%b}",
        h.seq, h.startWallMs, h.endWallMs, h.lat, h.lon, h.speedKmh, h.peakDoseRateMicroSvH, h.peakCps, h.ratio, h.sigma, h.lengthM, h.tooFast,
    )

    fun parseHotspot(json: String): RoadHotspot? {
        val f = fields(json)
        return RoadHotspot(
            seq = f.num("seq")?.toInt() ?: return null,
            startWallMs = f.num("startMs")?.toLong() ?: return null,
            endWallMs = f.num("endMs")?.toLong() ?: return null,
            lat = f.num("lat") ?: return null,
            lon = f.num("lon") ?: return null,
            speedKmh = f.num("speedKmh") ?: 0.0,
            peakDoseRateMicroSvH = f.num("doseUSvH") ?: 0.0,
            peakCps = f.num("cps") ?: 0.0,
            ratio = f.num("ratio") ?: 0.0,
            sigma = f.num("sigma") ?: 0.0,
            lengthM = f.num("lengthM") ?: 0.0,
            tooFast = f["tooFast"] == "true",
        )
    }

    fun pin(p: RevisitPin): String = String.format(
        Locale.ROOT,
        "{\"lat\":%.7f,\"lon\":%.7f,%s\"speedKmh\":%.1f,\"doseUSvH\":%.4f,\"cps\":%.2f,\"tooFast\":%b}",
        p.lat, p.lon, p.accuracyM?.let { String.format(Locale.ROOT, "\"accuracyM\":%.1f,", it) } ?: "", p.speedKmh,
        p.peakDoseRateMicroSvH, p.peakCps, p.tooFast,
    )

    /** [wallMs] is the event's time (the pin's time). */
    fun parsePin(wallMs: Long, json: String): RevisitPin? {
        val f = fields(json)
        return RevisitPin(
            wallMs = wallMs,
            lat = f.num("lat") ?: return null,
            lon = f.num("lon") ?: return null,
            accuracyM = f.num("accuracyM")?.toFloat(),
            speedKmh = f.num("speedKmh") ?: 0.0,
            peakDoseRateMicroSvH = f.num("doseUSvH") ?: 0.0,
            peakCps = f.num("cps") ?: 0.0,
            tooFast = f["tooFast"] == "true",
        )
    }

    private val FIELD = Regex("\"([A-Za-z]+)\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?|true|false)")

    private fun fields(json: String): Map<String, String> =
        FIELD.findAll(json).associate { it.groupValues[1] to it.groupValues[2] }

    private fun Map<String, String>.num(key: String): Double? = this[key]?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
