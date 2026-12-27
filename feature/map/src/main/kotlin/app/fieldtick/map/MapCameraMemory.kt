package app.fieldtick.map

import android.content.Context
import android.content.SharedPreferences

/** Where the Map tab's camera was left (and whether it was following the user). */
data class SavedCamera(
    val lat: Double,
    val lon: Double,
    val zoom: Double,
    val bearingDeg: Double = 0.0,
    val follow: Boolean = false,
) {
    val center: LatLon get() = LatLon(lat, lon)
    val isValid: Boolean get() = center.isValid && zoom.isFinite() && zoom in 0.0..24.0 && bearingDeg.isFinite()
}

/** What the camera should do when the Map tab opens. */
sealed interface StartFraming {
    /** Back where the user left it (tab switch, sheet, rotation, process death). */
    data class Restore(val camera: SavedCamera) : StartFraming

    /** A session track is known: show all of it. */
    data class FitTrack(val bounds: GeoBounds) : StartFraming

    /** Only a GPS fix: zoom in on the user at walking scale. */
    data class ZoomToFix(val at: LatLon, val zoom: Double) : StartFraming

    /** Nothing to frame yet (no memory, no fix, no track): keep the world view until something arrives. */
    data object Wait : StartFraming
}

object MapStartFraming {
    /** Zoom for "I am here" (about 1 km across a phone screen). */
    const val FIX_ZOOM = 15.0

    /** A track needs at least this many points to be worth fitting. */
    const val MIN_TRACK_POINTS = 2

    /** Zoom below which a camera is just the world view and not something the user chose (the default is 6.5). */
    private const val WORLD_ZOOM = 7.0

    fun decide(saved: SavedCamera?, position: LatLon?, track: List<LatLon>): StartFraming {
        // A restored camera that never got past the world view is not "where the user left it": better framing exists.
        if (saved != null && saved.isValid && saved.zoom >= WORLD_ZOOM) return StartFraming.Restore(saved)
        if (track.size >= MIN_TRACK_POINTS) GeoBounds.of(track)?.let { return StartFraming.FitTrack(it) }
        if (position != null && position.isValid) return StartFraming.ZoomToFix(position, FIX_ZOOM)
        return StartFraming.Wait
    }

    /** Bounds of a recorded track, or null when there are too few valid points. */
    fun trackBounds(track: List<LatLon>): GeoBounds? =
        if (track.size < MIN_TRACK_POINTS) null else GeoBounds.of(track)
}

/**
 * Remembers the Map tab camera across tab switches and rotation (in memory) and across process death
 * (SharedPreferences). The map is recreated whenever its composition leaves, so without this it would
 * restart at the world view every time.
 */
class MapCameraStore(private val prefs: SharedPreferences?) {
    @Volatile
    var last: SavedCamera? = prefs?.let(::read)
        private set

    fun save(camera: SavedCamera) {
        if (!camera.isValid) return
        last = camera
        prefs?.edit()
            ?.putLong(LAT, camera.lat.toRawBits())
            ?.putLong(LON, camera.lon.toRawBits())
            ?.putFloat(ZOOM, camera.zoom.toFloat())
            ?.putFloat(BEARING, camera.bearingDeg.toFloat())
            ?.putBoolean(FOLLOW, camera.follow)
            ?.apply()
    }

    fun clear() {
        last = null
        prefs?.edit()?.clear()?.apply()
    }

    private fun read(p: SharedPreferences): SavedCamera? {
        if (!p.contains(LAT) || !p.contains(LON) || !p.contains(ZOOM)) return null
        val c = SavedCamera(
            lat = Double.fromBits(p.getLong(LAT, 0L)),
            lon = Double.fromBits(p.getLong(LON, 0L)),
            zoom = p.getFloat(ZOOM, 0f).toDouble(),
            bearingDeg = p.getFloat(BEARING, 0f).toDouble(),
            follow = p.getBoolean(FOLLOW, false),
        )
        return c.takeIf { it.isValid }
    }

    companion object {
        private const val FILE = "map_camera"
        private const val LAT = "lat"
        private const val LON = "lon"
        private const val ZOOM = "zoom"
        private const val BEARING = "bearing"
        private const val FOLLOW = "follow"

        @Volatile
        private var instance: MapCameraStore? = null

        fun get(context: Context): MapCameraStore =
            instance ?: synchronized(this) {
                instance ?: MapCameraStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)).also { instance = it }
            }
    }
}
