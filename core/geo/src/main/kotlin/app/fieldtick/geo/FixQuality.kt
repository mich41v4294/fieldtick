package app.fieldtick.geo

/**
 * The GPS fix-quality cut-offs of the app, one named value per purpose, so "how bad a fix is still good enough" is a
 * decision written down once instead of a literal per screen. Values are horizontal accuracy radii in metres (68 %).
 *
 * They are deliberately NOT one number: a drawn line tolerates more than a coverage lane or a hotspot estimate.
 * Order of strictness: [PEAK_AND_AREA_M] (15) < [TRACK_RECORDING_AND_HEAT_M] (25) < [TRACK_DISPLAY_M] (30) = [DISTANCE_DRIVING_M] (30) < [DISTANCE_M] (50).
 *
 * Gates that stay local because their purpose differs: `SpeedEstimator` (40 m, a velocity needs only a rough position),
 * car mode (`CarParams`, 30 m at vehicle speed), `CoverageMarker` presets (the lane footprint model),
 * `SessionTrim.POOR_ACCURACY_M` (100 m, trim anchors), `PeakLocator`'s 8 m is an assumed accuracy for fixes without one.
 */
object FixQuality {
    /** Map track points: poorer fixes smear the drawn line and the in-session heat grid. */
    const val TRACK_DISPLAY_M: Float = 30f

    /**
     * Fixes the track recorder keeps, and therefore the cut-off of the per-session and history heat grids
     * (they must see exactly the samples the recorder accepted).
     */
    const val TRACK_RECORDING_AND_HEAT_M: Float = 25f

    /** Walked boundaries, coverage lanes and peak localisation: a position error beyond this moves the result by a cell or a lane. */
    const val PEAK_AND_AREA_M: Float = 15f

    /** Distance totals: a fix poorer than this adds no length (the jitter would inflate it); speed gate: [PathLength.MAX_WALKING_MPS]. */
    const val DISTANCE_M: Double = 50.0

    /** Distance totals while driving: at vehicle speed a poor fix displaces the position by whole lanes, so the gate is tighter. */
    const val DISTANCE_DRIVING_M: Double = 30.0
}
