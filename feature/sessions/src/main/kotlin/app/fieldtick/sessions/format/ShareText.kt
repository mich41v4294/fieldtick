package app.fieldtick.sessions.format

import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.ExportFind
import app.fieldtick.export.RadiaCodeNames
import app.fieldtick.geo.Coordinates
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.SharingConfig
import app.fieldtick.export.ExportFormat
import app.fieldtick.export.FindValues
import app.fieldtick.export.ZhavaMista
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionHeader
import app.fieldtick.sessions.model.SessionsMapper
import java.time.ZoneId

/**
 * Plain-text shares (clipboard / Žhavá místa form). Numbers use dots so they paste into any form.
 *
 * Everything here is **public**: coordinates are blurred by `SharingConfig.publishBlur` (at least
 * `MIN_PUBLISH_BLUR_M` unless the user confirmed the exact location for this share), devices are named by
 * model only and private notes are never included.
 */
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

    /** Blurred (publish-clamped) point, or null when unknown/invalid. */
    fun blurredPoint(lat: Double?, lon: Double?, blurMeters: Int, exactConfirmed: Boolean = false): CoordinateBlur.Shared? {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return null
        if (!Coordinates.isUsable(lat, lon)) return null
        return CoordinateBlur.blur(lat, lon, SharingConfig.publishBlur(blurMeters, exactConfirmed))
    }

    /** Map URL for a (blurred) point, or the map's home page. */
    fun zhavaUrl(lat: Double?, lon: Double?, blurMeters: Int, exactConfirmed: Boolean = false): String =
        blurredPoint(lat, lon, blurMeters, exactConfirmed)?.let { ZhavaMista.mapUrl(it) } ?: ZhavaMista.MAP_BASE_URL

    fun sessionSummary(
        h: SessionHeader,
        title: String,
        hottestLat: Double?,
        hottestLon: Double?,
        blurMeters: Int,
        zone: ZoneId,
        labels: SessionLabels = SessionLabels(),
        exactConfirmed: Boolean = false,
        doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    ): String = buildString {
        append(labels.walk).append(": ").append(title.replace('\n', ' ')).append('\n')
        append(FindValues.dateTime(h.startWallMs, zone))
        h.endWallMs?.let { append(" – ").append(ExportFormat.pattern(it, "HH:mm", zone)) }
        append('\n')
        append(labels.max).append(": ").append(FindValues.doseRate(doseUnit.fromMicroSvH(h.maxDoseRate))).append(' ').append(doseUnit.exportLabel)
        h.maxRatio?.takeIf { it.isFinite() }?.let { append(" (×").append(FindValues.ratio(it)).append(' ').append(labels.background).append(')') }
        h.backgroundMicroSvH?.let { append(", ").append(labels.background).append(' ').append(FindValues.doseRate(doseUnit.fromMicroSvH(it))).append(' ').append(doseUnit.exportLabel) }
        append('\n')
        append(labels.dose).append(": ").append(FindValues.doseRate(h.sessionDoseMicroSv)).append(" \u00B5Sv") // shared text keeps the micro sign U+00B5, like the dose-rate unit above
        append(", ").append(labels.distance).append(": ").append(ExportFormat.decimal(h.distanceM / 1000.0, 2)).append(" km\n")
        // Model only: a serial identifies the owner's detector.
        val device = RadiaCodeNames.publicDevice(h.deviceModel.ifBlank { RadiaCodeNames.modelName(null, h.deviceSerial).orEmpty() })
        if (device != null) append(labels.device).append(": ").append(device).append('\n')
        blurredPoint(hottestLat, hottestLon, blurMeters, exactConfirmed)?.let { p ->
            append(labels.location).append(": ").append(p.format())
            if (p.radiusM > 0) append(" (").append(labels.approx.replace("%s", p.radiusM.toString())).append(')')
            append('\n')
            append(labels.map).append(": ").append(ZhavaMista.mapUrl(p)).append('\n')
        }
    }.trimEnd('\n')

    /** Find summary via `:core:export` (publish blur, missing positions); model only, no note. */
    fun findSummary(
        f: FindItem,
        blurMeters: Int,
        zone: ZoneId,
        labels: ZhavaMista.Labels = ZhavaMista.Labels(),
        exactConfirmed: Boolean = false,
        doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    ): String = ZhavaMista.findSummary(
        publicFind(f), blurMeters, zone, labels, includeNote = false, exactConfirmed = exactConfirmed, doseUnit = doseUnit,
    )

    /** The find as public text sees it: model instead of serial, no note, no photo name. */
    fun publicFind(f: FindItem): ExportFind =
        SessionsMapper.exportFind(f).copy(device = f.deviceModel.ifBlank { null }, note = "", photoFileName = null).let {
            // "Placed on map" without a reading: print "—", never "0 µSv/h".
            if (f.hasReading) it else it.copy(doseRateMicroSvH = Double.NaN, cps = null, ratio = null)
        }
}
