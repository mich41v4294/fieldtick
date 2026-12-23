package app.fieldtick.ui.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** Detector screen (identity, controls, scan & pair). CONTRACT with the navigation graph. */
@Composable
fun DeviceRoute(onBack: () -> Unit, onOpenDiagnostics: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Device") }
}
