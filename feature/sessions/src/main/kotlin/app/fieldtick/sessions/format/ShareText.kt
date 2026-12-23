package app.fieldtick.sessions.format

import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.ExportFormat
import app.fieldtick.export.FindValues
import app.fieldtick.export.ZhavaMista
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionHeader
import app.fieldtick.sessions.model.SessionsMapper
import java.time.ZoneId

/** Plain-text shares (clipboard / Žhavá místa form). Numbers use dots so they paste into any form. */
object ShareText {

    /** Labels for [sessionSummary]; defaults are English, the screens pass localised ones. */
    data class SessionLabels(
        val walk: String = "Walk",
        val max: String = "Max",
        val background: String = "background",
        val dose: String = "Session dose",
        val distance: String = "Distance",
        val device: String = "Device",
        val location: String = "Hottest point",
        val approx: String = "approx. ±%s m",
        val map: String = "Map",
    )

    /** Blurred hottest point of a session, or null when unknown/invalid. */
    fun blurredPoint(lat: Double?, lon: Double?, blurMeters: Int): CoordinateBlur.Shared? {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return CoordinateBlur.blur(lat, lon, blurMeters.coerceAtLeast(0))
    }

    /** Map URL for a (blurred) point, or the map's home page. */
    fun zhavaUrl(lat: Double?, lon: Double?, blurMeters: Int): String =
        blurredPoint(lat, lon, blurMeters)?.let { ZhavaMista.mapUrl(it) } ?: ZhavaMista.MAP_BASE_URL

    fun sessionSummary(
        h: SessionHeader,
        title: String,
        hottestLat: Double?,
        hottestLon: Double?,
        blurMeters: Int,
        zone: ZoneId,
        labels: SessionLabels = SessionLabels(),
    ): String = buildString {
        append(labels.walk).append(": ").append(title.replace('\n', ' ')).append('\n')
        append(FindValues.dateTime(h.startWallMs, zone))
        h.endWallMs?.let { append(" – ").append(ExportFormat.pattern(it, "HH:mm", zone)) }
        append('\n')
        append(labels.max).append(": ").append(FindValues.doseRate(h.maxDoseRate)).append(" µSv/h")
        h.maxRatio?.takeIf { it.isFinite() }?.let { append(" (×").append(FindValues.ratio(it)).append(' ').append(labels.background).append(')') }
        h.backgroundMicroSvH?.let { append(", ").append(labels.background).append(' ').append(FindValues.doseRate(it)).append(" µSv/h") }
        append('\n')
        append(labels.dose).append(": ").append(FindValues.doseRate(h.sessionDoseMicroSv)).append(" µSv")
        append(", ").append(labels.distance).append(": ").append(ExportFormat.decimal(h.distanceM / 1000.0, 2)).append(" km\n")
        val device = listOf(h.deviceModel, h.deviceSerial).filter { it.isNotBlank() }.distinct().joinToString(" ")
        if (device.isNotBlank()) append(labels.device).append(": ").append(device).append('\n')
        blurredPoint(hottestLat, hottestLon, blurMeters)?.let { p ->
            append(labels.location).append(": ").append(p.format())
            if (p.radiusM > 0) append(" (").append(labels.approx.replace("%s", p.radiusM.toString())).append(')')
            append('\n')
            append(labels.map).append(": ").append(ZhavaMista.mapUrl(p)).append('\n')
        }
    }.trimEnd('\n')

    /** Find summary via `:core:export` (handles blur and missing positions). */
    fun findSummary(f: FindItem, blurMeters: Int, zone: ZoneId, labels: ZhavaMista.Labels = ZhavaMista.Labels()): String =
        ZhavaMista.findSummary(SessionsMapper.exportFind(f), blurMeters, zone, labels)
}
