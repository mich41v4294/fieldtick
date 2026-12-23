package app.fieldtick.wear.surfaces

import android.content.Context
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.createMaterialScope
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceStatus

/* Android Studio tile previews (tiles-tooling-preview). Not used at runtime. */

private fun preview(context: Context, m: SurfaceModel): TilePreviewData {
    val scope = ProtoLayoutScope()
    return TilePreviewData(onTileResourceRequest = { scope.collectResources() }) { request ->
        val now = System.currentTimeMillis()
        val model = m.copy(receivedWallMs = now, staleAtWallMs = if (m.showsRate) now + 15_000 else null)
        DoseTile.tile(createMaterialScope(context, request.deviceConfiguration, true, ColorScheme(), scope), model, null, now, nonce = 0)
    }
}

@Preview(device = WearDevices.LARGE_ROUND)
@Preview(device = WearDevices.SMALL_ROUND)
fun doseTileLivePreview(context: Context) = preview(context, ComplicationFactory.PREVIEW_MODEL)

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileWarningPreview(context: Context) = preview(
    context,
    ComplicationFactory.PREVIEW_MODEL.copy(level = AlarmLevel.WARNING, doseRate = 14.2f, cps = 2_400f, ratio = 95f),
)

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileStalePreview(context: Context) = preview(context, ComplicationFactory.PREVIEW_MODEL.asStale())

@Preview(device = WearDevices.LARGE_ROUND)
fun doseTileNoSessionPreview(context: Context) = preview(context, SurfaceModel(SurfaceStatus.NO_DATA, AlarmLevel.NONE, heroCps = false))
