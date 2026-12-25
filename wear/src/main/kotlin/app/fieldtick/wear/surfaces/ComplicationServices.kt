package app.fieldtick.wear.surfaces

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService

/**
 * Shared base: both complications render the same [app.fieldtick.wear.logic.SurfaceModel] (the last frame from
 * the phone, judged for freshness right now) and are pushed by [Surfaces] when new frames arrive.
 */
abstract class FieldTickComplicationService(private val kind: ComplicationKind) : SuspendingTimelineComplicationDataSourceService() {

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline? {
        val factory = ComplicationFactory(this)
        if (!factory.supports(kind, request.complicationType)) return null
        return factory.timeline(kind, request.complicationType, Surfaces.model(this), Surfaces.complicationGraceMs(this))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = ComplicationFactory(this, tapAction = null).preview(kind, type)

    override fun onComplicationActivated(complicationInstanceId: Int, type: ComplicationType) {
        Surfaces.onComplicationActivated(this, "${kind.name}:$complicationInstanceId")
    }

    override fun onComplicationDeactivated(complicationInstanceId: Int) {
        Surfaces.onComplicationDeactivated(this, "${kind.name}:$complicationInstanceId")
    }
}

/** "Dose rate": µSv/h (or cps, following the watch app's unit choice) with a log-scale gauge. */
class DoseRateComplicationService : FieldTickComplicationService(ComplicationKind.DOSE_RATE)

/** "Cumulative dose": the session dose, plus the detector's own total in the long form. */
class CumulativeDoseComplicationService : FieldTickComplicationService(ComplicationKind.CUMULATIVE_DOSE)

/** "Status": the alarm level, or the recording/battery/link details while everything is fine. */
class StatusComplicationService : FieldTickComplicationService(ComplicationKind.STATUS)
