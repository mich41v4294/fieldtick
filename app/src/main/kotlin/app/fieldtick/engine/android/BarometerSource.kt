package app.fieldtick.engine.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock

/** Latest ambient air pressure, for the session recorder (see the elevation profile). */
interface PressureSource {
    /** Latest reading in hPa, or null when the phone has no barometer or the reading is stale. */
    fun latestHpa(): Double?

    /** Starts listening (idempotent); a no-op without a barometer. */
    fun start()

    /** Stops listening (idempotent). */
    fun stop()
}

/**
 * Gives the barometer to the newest recording. Recordings can overlap for a moment (a stop still flushing while the next
 * recording starts); plain start/stop calls let the old recording's stop switch the sensor off under the new one, which
 * then recorded no pressure at all. Only the newest holder's release stops it; a holder that never releases is replaced
 * by the next recording (no permanent leak).
 */
internal class PressureLeases(private val source: PressureSource) {
    private var newest = 0
    private var listening = false

    /** Starts listening for a new recording, which becomes the owner. The returned release is idempotent. */
    @Synchronized
    fun acquire(): () -> Unit {
        if (!listening) {
            source.start()
            listening = true
        }
        val token = ++newest
        return { release(token) }
    }

    @Synchronized
    private fun release(token: Int) {
        if (token == newest && listening) {
            source.stop()
            listening = false
        }
    }

    fun latestHpa(): Double? = source.latestHpa()
}

/**
 * The phone's barometer (`TYPE_PRESSURE`, no permission needed). It listens only while a session records, at the
 * normal (slow) sensor rate, and a reading older than [STALE_MS] counts as absent, so the recorder never attaches an
 * out-of-date pressure to a sample.
 */
class BarometerSource(context: Context) : PressureSource {
    private val sensors = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_PRESSURE)

    @Volatile private var hpa: Float = Float.NaN
    @Volatile private var atElapsedMs: Long = 0L
    private var registered = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values.firstOrNull() ?: return
            if (!v.isFinite()) return
            hpa = v
            atElapsedMs = SystemClock.elapsedRealtime()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @Synchronized override fun start() {
        val s = sensor ?: return
        if (registered) return
        registered = sensors?.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL) == true
    }

    @Synchronized override fun stop() {
        if (!registered) return
        sensors?.unregisterListener(listener)
        registered = false
        hpa = Float.NaN
    }

    override fun latestHpa(): Double? {
        val v = hpa
        if (v.isNaN() || SystemClock.elapsedRealtime() - atElapsedMs > STALE_MS) return null
        return v.toDouble()
    }

    private companion object {
        const val STALE_MS = 10_000L
    }
}
