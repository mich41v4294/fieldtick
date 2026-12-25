package app.fieldtick.wear.surfaces

import android.content.ComponentName
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceHolder
import androidx.wear.watchface.CanvasComplication
import androidx.wear.watchface.CanvasComplicationFactory
import androidx.wear.watchface.CanvasType
import androidx.wear.watchface.ComplicationSlot
import androidx.wear.watchface.ComplicationSlotsManager
import androidx.wear.watchface.DrawMode
import androidx.wear.watchface.RenderParameters
import androidx.wear.watchface.Renderer
import androidx.wear.watchface.WatchFace
import androidx.wear.watchface.WatchFaceService
import androidx.wear.watchface.WatchFaceType
import androidx.wear.watchface.WatchState
import androidx.wear.watchface.complications.ComplicationSlotBounds
import androidx.wear.watchface.complications.DefaultComplicationDataSourcePolicy
import androidx.wear.watchface.complications.SystemDataSources
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.rendering.CanvasComplicationDrawable
import androidx.wear.watchface.complications.rendering.ComplicationDrawable
import androidx.wear.watchface.style.CurrentUserStyleRepository
import app.fieldtick.wear.logic.WatchFaceLayout
import java.time.ZonedDateTime

/**
 * The FieldTick watch face: a minimal analog dial (ticks and two hands, nothing else) whose only
 * data is the three [ComplicationSlot]s — dose-rate gauge on top, session-dose gauge below, status
 * on the left. The slots are *fixed* to our complication data sources ([DoseRateComplicationService],
 * [CumulativeDoseComplicationService], [StatusComplicationService]), the same providers stock watch
 * faces (including Samsung's) offer, so the face and a stock face can never disagree about a value.
 *
 * Note: the whole AndroidX watchface library is deprecated by Google in favour of Watch Face Format,
 * but WFF cannot render a third-party complication data source's live values on all devices, and the
 * face must show real readings — so this remains the supported way to ship it.
 */
@Suppress("DEPRECATION")
object FieldTickWatchFace {
    /** The stock complication drawing (the same one stock watch faces use), per slot. */
    class CanvasComplicationSlotFactory(private val context: Context) : CanvasComplicationFactory {
        override fun create(watchState: WatchState, invalidateCallback: CanvasComplication.InvalidateCallback): CanvasComplication =
            CanvasComplicationDrawable(ComplicationDrawable(context), watchState, invalidateCallback)
    }

    /** The three slots of the face, in [WatchFaceLayout] geometry, each fixed to one of our providers. */
    fun createSlots(context: Context): List<ComplicationSlot> {
        val factory = CanvasComplicationSlotFactory(context)
        fun slot(
            id: Int,
            bounds: WatchFaceLayout.UnitRect,
            service: Class<*>,
            defaultType: ComplicationType,
            supported: List<ComplicationType>,
        ): ComplicationSlot {
            val rect = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
            return ComplicationSlot.createRoundRectComplicationSlotBuilder(
                id,
                factory,
                supported,
                // Fixed to our provider and default type: the face works out of the box, with no
                // configuration screen, and the system keeps the slot fed like it feeds any
                // complication data source.
                DefaultComplicationDataSourcePolicy(
                    ComponentName(context, service),
                    defaultType,
                    SystemDataSources.NO_DATA_SOURCE,
                    ComplicationType.NOT_CONFIGURED,
                ),
                ComplicationSlotBounds(rect),
            ).setFixedComplicationDataSource(true).build()
        }
        val textTypes = listOf(ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT)
        return listOf(
            slot(
                WatchFaceLayout.ID_DOSE_RATE, WatchFaceLayout.DOSE_RATE, DoseRateComplicationService::class.java,
                ComplicationType.RANGED_VALUE, listOf(ComplicationType.RANGED_VALUE) + textTypes,
            ),
            slot(
                WatchFaceLayout.ID_DOSE, WatchFaceLayout.DOSE, CumulativeDoseComplicationService::class.java,
                ComplicationType.RANGED_VALUE, listOf(ComplicationType.RANGED_VALUE) + textTypes,
            ),
            slot(
                WatchFaceLayout.ID_STATUS, WatchFaceLayout.STATUS, StatusComplicationService::class.java,
                ComplicationType.SHORT_TEXT, textTypes,
            ),
        )
    }
}

/** One complication to draw: the slot's renderer, its pixel bounds and its id. */
data class WatchFaceComplication(val id: Int, val renderer: CanvasComplication, val bounds: Rect)

/**
 * The face drawing, free of any service plumbing so tests (and the README screenshots) can run the
 * exact production code: black background, a quiet minute track, the complications, then the hands.
 */
@Suppress("DEPRECATION")
object WatchFaceDraw {
    // Deliberately quiet: black, two greys and white. The only colour on the face comes from the
    // complications themselves (the level colour ramp of the gauges).
    private const val TICK_MINUTE = 0xFF313539.toInt()
    private const val TICK_HOUR = 0xFF7E8489.toInt()
    private const val TICK_MINUTE_DIM = 0xFF1B1E21.toInt()
    private const val TICK_HOUR_DIM = 0xFF42474B.toInt()
    private const val HAND = 0xFFE8EAED.toInt()
    private const val HAND_DIM = 0xFF9AA0A6.toInt()

    fun draw(
        canvas: Canvas,
        sizePx: Int,
        zonedDateTime: ZonedDateTime,
        renderParameters: RenderParameters,
        complications: List<WatchFaceComplication>,
    ) {
        val dim = renderParameters.drawMode != DrawMode.INTERACTIVE
        canvas.drawColor(Color.BLACK)
        drawTicks(canvas, sizePx, dim)
        for (c in complications) c.renderer.render(canvas, c.bounds, zonedDateTime, renderParameters, c.id)
        drawHands(canvas, sizePx, zonedDateTime, dim)
    }

    private fun drawTicks(canvas: Canvas, sizePx: Int, dim: Boolean) {
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until 60) {
            val hour = i % 5 == 0
            val (dx, dy) = WatchFaceLayout.direction(i * 6f)
            paint.color = when {
                hour -> if (dim) TICK_HOUR_DIM else TICK_HOUR
                else -> if (dim) TICK_MINUTE_DIM else TICK_MINUTE
            }
            paint.strokeWidth = (if (hour) 0.009f else 0.004f) * sizePx
            val outer = WatchFaceLayout.TICK_OUTER * sizePx
            val inner = (if (hour) WatchFaceLayout.TICK_HOUR_INNER else WatchFaceLayout.TICK_MINUTE_INNER) * sizePx
            canvas.drawLine(cx + dx * outer, cy + dy * outer, cx + dx * inner, cy + dy * inner, paint)
        }
    }

    private fun drawHands(canvas: Canvas, sizePx: Int, zonedDateTime: ZonedDateTime, dim: Boolean) {
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = if (dim) HAND_DIM else HAND
        }
        fun hand(degrees: Float, length: Float, width: Float) {
            val (dx, dy) = WatchFaceLayout.direction(degrees)
            paint.strokeWidth = width * sizePx
            canvas.drawLine(cx, cy, cx + dx * length * sizePx, cy + dy * length * sizePx, paint)
        }
        hand(WatchFaceLayout.hourHandDegrees(zonedDateTime), WatchFaceLayout.HOUR_HAND, 0.020f)
        hand(WatchFaceLayout.minuteHandDegrees(zonedDateTime), WatchFaceLayout.MINUTE_HAND, 0.013f)
        // Centre hub: a white dot with a black core, so the hands read as one piece.
        paint.style = Paint.Style.FILL
        paint.strokeWidth = 0f
        canvas.drawCircle(cx, cy, 0.018f * sizePx, paint)
        paint.color = Color.BLACK
        canvas.drawCircle(cx, cy, 0.008f * sizePx, paint)
    }
}

/**
 * The watch face service. Everything interesting lives in [FieldTickWatchFace.createSlots] and
 * [WatchFaceDraw]; this only wires the framework together.
 */
@Suppress("DEPRECATION")
class FieldTickWatchFaceService : WatchFaceService() {
    override fun createComplicationSlotsManager(currentUserStyleRepository: CurrentUserStyleRepository): ComplicationSlotsManager =
        ComplicationSlotsManager(FieldTickWatchFace.createSlots(this), currentUserStyleRepository)

    override suspend fun createWatchFace(
        surfaceHolder: SurfaceHolder,
        watchState: WatchState,
        complicationSlotsManager: ComplicationSlotsManager,
        currentUserStyleRepository: CurrentUserStyleRepository,
    ): WatchFace = WatchFace(
        WatchFaceType.ANALOG,
        FieldTickRenderer(surfaceHolder, currentUserStyleRepository, watchState, complicationSlotsManager),
    )

    /** Canvas renderer: the face redraws at most once a second (the hands move per minute). */
    private class FieldTickRenderer(
        surfaceHolder: SurfaceHolder,
        currentUserStyleRepository: CurrentUserStyleRepository,
        watchState: WatchState,
        private val slotsManager: ComplicationSlotsManager,
    ) : Renderer.CanvasRenderer2<FieldTickRenderer.Assets>(
        surfaceHolder,
        currentUserStyleRepository,
        watchState,
        CanvasType.HARDWARE,
        // 1 fps: no second hand, and the complications are pushed to us anyway.
        1_000L,
        /* clearWithBackgroundTintBeforeRenderingHighlightLayer = */ false,
    ) {
        class Assets : Renderer.SharedAssets {
            override fun onDestroy() {}
        }

        override suspend fun createSharedAssets(): Assets = Assets()

        override fun render(canvas: Canvas, bounds: Rect, zonedDateTime: ZonedDateTime, sharedAssets: Assets) {
            val screen = Rect(0, 0, bounds.width(), bounds.height())
            val complications = slotsManager.complicationSlots.values
                .filter { it.enabled }
                .map { WatchFaceComplication(it.id, it.renderer, it.computeBounds(screen)) }
            WatchFaceDraw.draw(canvas, bounds.width(), zonedDateTime, renderParameters, complications)
        }

        override fun renderHighlightLayer(canvas: Canvas, bounds: Rect, zonedDateTime: ZonedDateTime, sharedAssets: Assets) {
            // The slots are fixed data sources; there is nothing to edit or highlight.
        }
    }
}