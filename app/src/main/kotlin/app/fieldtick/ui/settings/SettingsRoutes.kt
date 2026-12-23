package app.fieldtick.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.fieldtick.settings.SettingsDestination

/**
 * Settings root and sections (ALARMS, SOUND, DISPLAY, WATCH, MAP, SHARING, BACKUP).
 * CONTRACT with the navigation graph — keep the signatures.
 */
@Composable
fun SettingsRoute(
    destination: SettingsDestination,
    onNavigate: (SettingsDestination) -> Unit,
    onBack: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Settings $destination") }
}

/** About screen. CONTRACT. */
@Composable
fun AboutRoute(onBack: () -> Unit, onOpenSafety: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("About") }
}
