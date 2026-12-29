package app.fieldtick.map.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DetectorLastKnown
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.HeatGridAggregator
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.model.AlarmLevel
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Synthetic survey around a dump: a zig-zag sweep with a hotspot in the middle. */
internal object PreviewData {
    private const val LAT0 = 50.3720
    private const val LON0 = 12.9150
    private val hot = LatLon(LAT0 + 0.00025, LON0 + 0.0004)

    val track: List<MapTrackPoint> = buildList {
        for (i in 0 until 400) {
            val t = i / 400.0
            val lat = LAT0 + t * 0.0006
            val lon = LON0 + 0.0008 * sin(t * 18) + 0.00005 * cos(t * 90)
            val dLat = (lat - hot.lat) * app.fieldtick.geo.Geo.METERS_PER_DEG_LAT
            val dLon = (lon - hot.lon) * 71_000
            val dose = 0.12 + 2.4 * exp(-(dLat * dLat + dLon * dLon) / 200.0)
            val level = when {
                dose >= 1.0 -> AlarmLevel.NOTICE
                else -> AlarmLevel.NONE
            }
            add(MapTrackPoint(lat, lon, dose, level, i * 1000L))
        }
    }

    val heat = HeatGridAggregator(4.0).apply { track.forEach { add(it) } }.snapshot()

    val finds = listOf(
        MapFind("f1", hot.lat, hot.lon, "Pitchblende?", 2.5, AlarmLevel.NOTICE),
        MapFind("f2", LAT0 + 0.0005, LON0 - 0.0006, "Torbernite crust", 0.6),
    )

    val position = MapPosition(track.last().lat, track.last().lon, accuracyM = 5f, headingDeg = 30f)
    val detector = DetectorLastKnown(LAT0 + 0.0001, LON0 - 0.0003, 0L)
    val scale = DoseColorScale(backgroundMicroSvH = 0.12)
}

@Preview(widthDp = 400, heightDp = 640)
@Composable
private fun SurveyMapPreview() {
    FieldTickTheme {
        SurveyMap(
            baseMap = BaseMap.TOPO,
            track = PreviewData.track,
            heatCells = PreviewData.heat,
            finds = PreviewData.finds,
            position = PreviewData.position,
            selectedFindId = "f1",
            detectorLastKnown = PreviewData.detector,
            colorScale = PreviewData.scale,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Preview(widthDp = 400, heightDp = 720)
@Composable
private fun SurveyMapGloveNavigatePreview() {
    FieldTickTheme {
        Box(Modifier.fillMaxSize()) {
            SurveyMap(
                baseMap = BaseMap.SATELLITE,
                track = PreviewData.track,
                heatCells = emptyList(),
                finds = PreviewData.finds,
                position = PreviewData.position,
                navigationTarget = LatLon(PreviewData.finds[1].lat, PreviewData.finds[1].lon),
                colorScale = PreviewData.scale,
                gloveMode = true,
                followPosition = false,
                modifier = Modifier.fillMaxSize(),
            )
            NavigateToFindCard(
                targetName = PreviewData.finds[1].title,
                target = LatLon(PreviewData.finds[1].lat, PreviewData.finds[1].lon),
                position = PreviewData.position,
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
            )
        }
    }
}
