package app.fieldtick.sessions.ui

import androidx.compose.runtime.staticCompositionLocalOf
import app.fieldtick.sessions.model.PeakPoint

/** The peak locator's estimates of the open session (one per hotspot), for the map to draw as dashed pins. */
val LocalSessionPeaks = staticCompositionLocalOf<List<PeakPoint>> { emptyList() }
