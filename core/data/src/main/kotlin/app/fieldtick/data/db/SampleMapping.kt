package app.fieldtick.data.db

import app.fieldtick.model.SamplePoint

/** Room row → the persistence-free [SamplePoint] the repositories hand out. */
fun SampleRow.toModel(): SamplePoint = SamplePoint(
    rowId = rowId, sessionId = sessionId, wallMs = wallMs, elapsedMs = elapsedMs, cps = cps, cpsErrPct = cpsErrPct,
    doseRateMicroSvH = doseRateMicroSvH, doseRateErrPct = doseRateErrPct, lat = lat, lon = lon, accuracyM = accuracyM,
    altitudeM = altitudeM, pressureHpa = pressureHpa,
)

/** [SamplePoint] → Room row (same fields; `rowId` 0 inserts a new row). */
fun SamplePoint.toRow(): SampleRow = SampleRow(
    rowId = rowId, sessionId = sessionId, wallMs = wallMs, elapsedMs = elapsedMs, cps = cps, cpsErrPct = cpsErrPct,
    doseRateMicroSvH = doseRateMicroSvH, doseRateErrPct = doseRateErrPct, lat = lat, lon = lon, accuracyM = accuracyM,
    altitudeM = altitudeM, pressureHpa = pressureHpa,
)
