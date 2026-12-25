package app.fieldtick.wear.surfaces

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.wear.watchface.CanvasComplication
import androidx.wear.watchface.DrawMode
import androidx.wear.watchface.MutableWatchState
import androidx.wear.watchface.RenderParameters
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.style.WatchFaceLayer
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.WatchFaceLayout
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Renders the production watch-face pipeline to a [Bitmap] without a watch-face service: the same
 * slot factory, the same [ComplicationFactory] data and the same [WatchFaceDraw] the renderer uses.
 * Shared by [WatchFaceRenderTest] and the README screenshots.
 */
object WatchFaceHarness {
    class SlotSpec(val id: Int, val kind: ComplicationKind, val type: ComplicationType, val rect: WatchFaceLayout.UnitRect)

    /** The three slots of [FieldTickWatchFace.createSlots], with the default type of each. */
    val SLOTS = listOf(
        SlotSpec(WatchFaceLayout.ID_DOSE_RATE, ComplicationKind.DOSE_RATE, ComplicationType.RANGED_VALUE, WatchFaceLayout.DOSE_RATE),
        SlotSpec(WatchFaceLayout.ID_DOSE, ComplicationKind.CUMULATIVE_DOSE, ComplicationType.RANGED_VALUE, WatchFaceLayout.DOSE),
        SlotSpec(WatchFaceLayout.ID_STATUS, ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, WatchFaceLayout.STATUS),
    )

    private class NoInvalidate : CanvasComplication.InvalidateCallback {
        override fun onInvalidate() {}
    }

    fun render(
        context: Context,
        model: SurfaceModel,
        zonedDateTime: ZonedDateTime,
        sizePx: Int = 450,
        ambient: Boolean = false,
    ): Bitmap {
        val dataFactory = ComplicationFactory(context, tapAction = null, locale = Locale.US)
        val slotFactory = FieldTickWatchFace.CanvasComplicationSlotFactory(context)
        val watchState = MutableWatchState().asWatchState()
        val renderParameters = RenderParameters(
            if (ambient) DrawMode.AMBIENT else DrawMode.INTERACTIVE,
            setOf(WatchFaceLayer.BASE, WatchFaceLayer.COMPLICATIONS),
        )
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val complications = SLOTS.map { spec ->
            val data = requireNotNull(dataFactory.data(spec.kind, spec.type, model)) { "no data for ${spec.kind}/${spec.type}" }
            val renderer = slotFactory.create(watchState, NoInvalidate())
            renderer.loadData(data, false)
            val r = spec.rect
            WatchFaceComplication(
                spec.id,
                renderer,
                Rect(
                    (r.left * sizePx).toInt(), (r.top * sizePx).toInt(),
                    (r.right * sizePx).toInt(), (r.bottom * sizePx).toInt(),
                ),
            )
        }
        WatchFaceDraw.draw(Canvas(bitmap), sizePx, zonedDateTime, renderParameters, complications)
        return bitmap
    }
}