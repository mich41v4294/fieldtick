package app.fieldtick.ui.map

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Android rotation-vector/compass headings, normalized clockwise from magnetic north. */
class CompassHeadingSource(context: Context) {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    fun headings(): Flow<Float> = callbackFlow {
        // Rotation vector is usually more accurate than the geomagnetic variant. Some devices
        // expose only the latter, so retain a fallback rather than disabling navigation there.
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        if (sensor == null) {
            close()
            return@callbackFlow
        }
        var lastSent: Float? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val heading = when (event.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR ->
                        rotationVectorHeading(event.values)
                    else -> null
                }
                // The rotation vector jitters at the sensor rate (tens of Hz) even for a phone lying still. Every emission rebuilds
                // the map state and redraws the map, so only a real turn (MIN_TURN_DEG from the last one sent) gets through.
                heading?.let { h ->
                    val last = lastSent
                    if (last == null || isTurn(last, h)) {
                        lastSent = h
                        trySend(h)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (!sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)) close()
        awaitClose { sensors.unregisterListener(listener) }
    }.distinctUntilChanged()

    private fun rotationVectorHeading(values: FloatArray): Float? {
        if (values.size < 4 || values.take(4).any { !it.isFinite() }) return null
        val rotation = FloatArray(9)
        val orientation = FloatArray(3)
        return runCatching {
            SensorManager.getRotationMatrixFromVector(rotation, values)
            SensorManager.getOrientation(rotation, orientation)
            headingFromAndroidAzimuth(orientation[0].toDouble())
        }.getOrNull()
    }

    companion object {
        /** Smallest heading change worth a redraw; the map cone is not readable to better than this. */
        internal const val MIN_TURN_DEG = 3f

        internal fun isTurn(last: Float, now: Float): Boolean {
            val d = kotlin.math.abs(now - last) % 360f
            return minOf(d, 360f - d) >= MIN_TURN_DEG
        }

        /** Android azimuth is already clockwise from magnetic north, like FieldTick headings. */
        internal fun headingFromAndroidAzimuth(azimuthRadians: Double): Float? =
            normalizeHeading(Math.toDegrees(azimuthRadians))

        internal fun normalizeHeading(degrees: Double): Float? =
            if (degrees.isFinite()) app.fieldtick.geo.Geo.normalizeDeg(degrees).toFloat() else null
    }
}
