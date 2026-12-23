package app.fieldtick.ui.onboarding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * First run: Welcome → Safety → Permissions checklist (+ "Try with simulator"). CONTRACT.
 * @param onFinished onboarding done (persist + show the app).
 * @param onTrySimulator the user wants to try the app without a detector (the host starts the simulator).
 */
@Composable
fun OnboardingRoute(onFinished: () -> Unit, onTrySimulator: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Button(onClick = onFinished) { Text("Done") } }
}

/** Setup checklist re-opened from Settings. CONTRACT. */
@Composable
fun PermissionsRoute(onBack: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Permissions") }
}

/** Safety note re-opened from About/Settings (read-only once accepted). CONTRACT. */
@Composable
fun SafetyRoute(onBack: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Safety") }
}
