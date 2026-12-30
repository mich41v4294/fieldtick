package app.fieldtick.model

/** One recorded reading with the position known at that moment (the persistence-free view of a stored sample). */
data class SamplePoint(
    val rowId: Long = 0,
    val sessionId: Long,
    val wallMs: Long,
    val elapsedMs: Long,
    val cps: Double,
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    val doseRateErrPct: Double = 0.0,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val altitudeM: Double? = null,
    /** Phone barometer reading at this sample (hPa) when the device has one; null otherwise and for older sessions. */
    val pressureHpa: Double? = null,
)

/**
 * One chart bucket: an envelope (min/avg/max) of all samples whose `wallMs` falls in the bucket. Plot `wallMs` (start of
 * the first sample in the bucket) on X.
 */
data class ChartPoint(
    val bucket: Long,
    val wallMs: Long,
    val cpsAvg: Double,
    val cpsMin: Double,
    val cpsMax: Double,
    val doseAvg: Double,
    val doseMin: Double,
    val doseMax: Double,
    val n: Int,
)

/** Who may see a find. Persisted as `isPrivate` + `shareWithGroup` so every older reader of `isPrivate` stays correct. */
enum class FindVisibility {
    /** Only me: never sent to the group, never published. */
    PRIVATE,
    /** Me and my group (while in an outing); never published. */
    GROUP,
    /** Shared with the group and may be published (cards, Žhavá místa, public exports). */
    PUBLIC,
}
