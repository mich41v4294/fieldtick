package app.fieldtick.sessions.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** The chart bucket currently scrubbed by the user, shared with the walk map. */
data class SessionChartSelection(
    val timeMs: Long,
    val doseRateMicroSvH: Double,
    val maxDoseRateMicroSvH: Double,
)

/**
 * The selection is composed by the session detail screen and consumed by its map slot. Keeping the
 * slot signature stable lets existing previews and tests continue to use a simple Modifier lambda.
 */
val LocalSessionChartSelection = staticCompositionLocalOf<SessionChartSelection?> { null }

/**
 * Lets the map slot (a tap on the full-screen track) report a position back to the session screen, so the profile chart
 * highlights it: the other half of the chart ⇄ map sync. The default ignores it (previews and tests).
 */
val LocalSessionChartSelectionSink = staticCompositionLocalOf<(SessionChartSelection?) -> Unit> { {} }
