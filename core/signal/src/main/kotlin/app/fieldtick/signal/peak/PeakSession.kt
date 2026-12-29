package app.fieldtick.signal.peak

/**
 * The rolling buffers behind the peak locator: recent readings and fixes, the start of the current hotspot episode,
 * and the pinpoint tracker. Plain state without threads or clocks: the engine feeds it on its own thread.
 */
class PeakSession(private val params: PeakParams = PeakParams()) {
    private val readings = ArrayDeque<PeakReading>()
    private val fixes = ArrayDeque<PeakFix>()
    private var episodeStartWallMs: Long? = null
    private var tracker: PinpointTracker? = null

    val pinpointActive: Boolean get() = tracker != null

    fun onReading(r: PeakReading) {
        readings.addLast(r)
        trim(readings, r.wallMs) { it.wallMs }
    }

    fun onFix(f: PeakFix) {
        if (fixes.lastOrNull()?.wallMs == f.wallMs) return
        fixes.addLast(f)
        trim(fixes, f.wallMs) { it.wallMs }
    }

    fun onHotspotEntered(wallMs: Long) {
        episodeStartWallMs = wallMs
    }

    /** The episode (if any) ended: its window is used by the next [locate] and then forgotten. */
    fun hasEpisode(): Boolean = episodeStartWallMs != null

    /**
     * Estimates the peak from the episode (with [EPISODE_LEAD_MS] before it started) or, on demand without an episode,
     * from the last [ON_DEMAND_MS].
     */
    fun locate(nowWallMs: Long, backgroundCps: Double): PeakResult {
        val start = episodeStartWallMs?.let { maxOf(it - EPISODE_LEAD_MS, nowWallMs - MAX_WINDOW_MS) } ?: (nowWallMs - ON_DEMAND_MS)
        episodeStartWallMs = null
        return PeakLocator.estimate(
            readings.filter { it.wallMs >= start },
            fixes.filter { it.wallMs >= start - SMOOTH_PAD_MS },
            backgroundCps, params,
        )
    }

    fun startPinpoint(episodePeakCps: Double, backgroundCps: Double) {
        tracker = PinpointTracker(episodePeakCps, backgroundCps)
    }

    fun stopPinpoint() {
        tracker = null
    }

    fun resetPinpointHold() {
        tracker?.reset()
    }

    /** The pinpoint state for a reading; null when pinpoint mode is off. */
    fun pinpoint(r: PeakReading): PinpointState? = tracker?.onReading(r.wallMs, r.cps, r.sigmaCps)

    /**
     * The direction of travel over the last few seconds (degrees clockwise from north), or null when the user has not
     * moved far enough for GPS noise not to dominate.
     */
    fun travelHeading(): Double? {
        val last = fixes.lastOrNull() ?: return null
        val from = fixes.lastOrNull { last.wallMs - it.wallMs >= HEADING_SPAN_MS } ?: fixes.firstOrNull() ?: return null
        val a = app.fieldtick.model.coverage.GeoPoint(from.lat, from.lon)
        val b = app.fieldtick.model.coverage.GeoPoint(last.lat, last.lon)
        if (app.fieldtick.model.coverage.Geo.distanceM(a, b) < HEADING_MIN_M) return null
        return app.fieldtick.model.coverage.Geo.bearingDeg(a, b)
    }

    fun lastFix(): PeakFix? = fixes.lastOrNull()

    fun clear() {
        readings.clear(); fixes.clear(); episodeStartWallMs = null; tracker = null
    }

    private fun <T> trim(q: ArrayDeque<T>, now: Long, t: (T) -> Long) {
        while (q.isNotEmpty() && now - t(q.first()) > KEEP_MS) q.removeFirst()
    }

    companion object {
        const val KEEP_MS = 180_000L
        const val EPISODE_LEAD_MS = 30_000L
        const val MAX_WINDOW_MS = 120_000L
        const val ON_DEMAND_MS = 90_000L
        private const val SMOOTH_PAD_MS = 10_000L
        private const val HEADING_SPAN_MS = 8_000L
        private const val HEADING_MIN_M = 5.0
    }
}
