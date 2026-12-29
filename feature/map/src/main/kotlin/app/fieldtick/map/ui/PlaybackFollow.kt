package app.fieldtick.map.ui

/** Screen-space margins (px) the playback marker must stay clear of: close button, transport bar, attribution. */
data class FollowInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** What the camera does for one playback position update. The zoom and the bearing are never part of it. */
sealed interface FollowAction {
    /** The marker is comfortably in view: leave the camera alone. */
    data object Hold : FollowAction

    /** Pan so the marker is centred in the free area, over [durationMs]; zoom, bearing and tilt stay. */
    data class Pan(val durationMs: Int) : FollowAction

    /** The marker is out of view (a seek, a fast speed): move there at once, no glide to catch up with. */
    data object Jump : FollowAction
}

/**
 * Camera decision of the session playback ("follow the marker"), kept free of MapLibre so it can be tested.
 * The marker is followed with a dead zone instead of a camera move per position update: updates arrive ~5 times a
 * second, and an eased animation started for each one stops and restarts constantly (the jitter), while a fit or a
 * zoom per update made the map breathe in and out.
 */
object PlaybackFollow {
    /** Share of the free area (per axis) in which the marker may move without the camera following. */
    const val DEAD_ZONE = 0.6f
    private const val MIN_PAN_MS = 400
    private const val MAX_PAN_MS = 900

    /**
     * @param followEnabled false once the user panned or zoomed (until the locate button or a new playback).
     * @param pointX marker position on screen in px; [pointY] likewise (null when the projection is not ready).
     * @param recenter the follow was just switched on: centre the marker even though it is in view.
     * @param panInFlight a pan of ours is still running; it is not restarted while the marker is still well in view.
     * @param tickIntervalMs time between position updates; the pan lasts a few of them.
     */
    fun decide(
        followEnabled: Boolean,
        pointX: Float?,
        pointY: Float?,
        viewWidth: Int,
        viewHeight: Int,
        insets: FollowInsets,
        recenter: Boolean = false,
        panInFlight: Boolean = false,
        tickIntervalMs: Long = 200,
    ): FollowAction {
        if (!followEnabled || pointX == null || pointY == null || viewWidth <= 0 || viewHeight <= 0) return FollowAction.Hold
        val left = insets.left.coerceAtLeast(0).toFloat()
        val top = insets.top.coerceAtLeast(0).toFloat()
        val right = (viewWidth - insets.right.coerceAtLeast(0)).toFloat()
        val bottom = (viewHeight - insets.bottom.coerceAtLeast(0)).toFloat()
        // Insets that leave nothing: fall back to the whole view rather than chase an impossible area.
        val free = if (right - left < 40f || bottom - top < 40f) floatArrayOf(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat()) else floatArrayOf(left, top, right, bottom)
        val visible = pointX in free[0]..free[2] && pointY in free[1]..free[3]
        if (!visible) return FollowAction.Jump.takeIf { !onScreen(pointX, pointY, viewWidth, viewHeight) } ?: pan(tickIntervalMs)
        if (recenter) return pan(tickIntervalMs)
        if (panInFlight) return FollowAction.Hold
        val mx = (free[2] - free[0]) * (1f - DEAD_ZONE) / 2f
        val my = (free[3] - free[1]) * (1f - DEAD_ZONE) / 2f
        val inside = pointX in (free[0] + mx)..(free[2] - mx) && pointY in (free[1] + my)..(free[3] - my)
        return if (inside) FollowAction.Hold else pan(tickIntervalMs)
    }

    /** Where the marker should end up: the centre of the free area (camera-centre offset is derived from it). */
    fun targetScreen(viewWidth: Int, viewHeight: Int, insets: FollowInsets): Pair<Float, Float> =
        (insets.left + (viewWidth - insets.right)) / 2f to (insets.top + (viewHeight - insets.bottom)) / 2f

    private fun onScreen(x: Float, y: Float, w: Int, h: Int) = x in 0f..w.toFloat() && y in 0f..h.toFloat()

    private fun pan(tickIntervalMs: Long) = FollowAction.Pan((tickIntervalMs * 3).toInt().coerceIn(MIN_PAN_MS, MAX_PAN_MS))
}
