package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.fieldtick.map.GeoBounds

/** Something the map should show when it opens. */
sealed interface MapFocus {
    /** Guide to a point (find, detector) with the navigate-to card. */
    data class Target(val lat: Double, val lon: Double, val name: String, val isDetector: Boolean = false) : MapFocus
    /** Show an area (offline region). */
    data class Area(val bounds: GeoBounds) : MapFocus
}

@Composable
fun MapRoute(onOpenFind: (Long) -> Unit, onOpenOfflineMaps: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Map") }
}

@Composable
fun OfflineMapsRoute(onBack: () -> Unit, onShowOnMap: (GeoBounds) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Offline maps") }
}
