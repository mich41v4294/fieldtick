package app.fieldtick.ui.diagnostics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** Diagnostics (log, record counts, captures, debug bundle, developer switches). CONTRACT. */
@Composable
fun DiagnosticsRoute(onBack: () -> Unit, onOpenDebug: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Diagnostics") }
}

/** Developer debug screen over the raw survey state. CONTRACT. */
@Composable
fun DebugRoute(onBack: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Debug") }
}
