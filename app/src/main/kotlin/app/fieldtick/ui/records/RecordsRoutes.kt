package app.fieldtick.ui.records

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/*
 * TEMPORARY STUBS. The records agent replaces this file wholesale with the real routes over
 * :feature:sessions and :feature:spectrum. Signatures are the contract with the navigation graph.
 */

@Composable
fun SessionsRoute(onOpenSession: (Long) -> Unit, onOpenFinds: () -> Unit, onOpenRocks: () -> Unit, onBack: (() -> Unit)?) =
    Stub("Sessions")

@Composable
fun SessionDetailRoute(sessionId: Long, onBack: () -> Unit, onOpenFind: (Long) -> Unit) = Stub("Session $sessionId")

@Composable
fun FindsRoute(onOpenFind: (Long) -> Unit, onOpenRocks: () -> Unit, onOpenSessions: () -> Unit) = Stub("Finds")

@Composable
fun FindDetailRoute(
    findId: Long,
    onBack: () -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onNavigateTo: (lat: Double, lon: Double, name: String) -> Unit,
) = Stub("Find $findId")

@Composable
fun RockRankingRoute(onBack: () -> Unit, onOpenFind: (Long) -> Unit) = Stub("Rock ranking")

@Composable
fun SpectrumRoute(snapshotId: Long?, onBack: (() -> Unit)?, onOpenSnapshots: () -> Unit) = Stub("Spectrum ${snapshotId ?: "live"}")

@Composable
fun SpectrumListRoute(onBack: () -> Unit, onOpenSnapshot: (Long) -> Unit) = Stub("Spectrum snapshots")

@Composable
private fun Stub(title: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(title) }
}
