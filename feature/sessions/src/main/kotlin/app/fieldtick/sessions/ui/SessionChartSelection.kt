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
