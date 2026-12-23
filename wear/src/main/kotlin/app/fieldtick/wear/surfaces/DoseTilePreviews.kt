package app.fieldtick.wear.surfaces

import android.content.Context
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceStatus

/* Android Studio tile previews (tiles-tooling-preview). Not used at runtime. */

private fun preview(context: Context, m: SurfaceModel): TilePreviewData {
    val scope = ProtoLayoutScope()
    return TilePreviewData(onTileResourceRequest = { scope.collectResources() }) { request ->
        val now = System.currentTimeMillis()
        val model = m.copy(receivedWallMs = now, staleAtWallMs = if (m.showsRate) now + 15_000 else null)
        DoseTile.tile(context, request.deviceConfiguration, scope, model, null, now, nonce = 0)
    }
}

/** The complications' preview reading plus the status-row fields only the tile shows. */
private val LIVE = ComplicationFactory.PREVIEW_MODEL.copy(
    sigma = 1.2f, trend = Trend.RISING, batteryPct = 82, recording = true, link = LinkState.CONNECTED, phoneReachable = true,
)

@Preview(device = WearDevices.LARGE_ROUND)
@Preview(device = WearDevices.SMALL_ROUND)
fun doseTileLivePreview(context: Context) = preview(context, LIVE)

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileWarningPreview(context: Context) = preview(
    context,
    LIVE.copy(level = AlarmLevel.WARNING, doseRate = 14.2f, cps = 2_400f, ratio = 95f, sigma = 38f),
)

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileStalePreview(context: Context) = preview(context, LIVE.asStale())

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileNoSessionPreview(context: Context) = preview(context, SurfaceModel(SurfaceStatus.NO_DATA, AlarmLevel.NONE, heroCps = false))
