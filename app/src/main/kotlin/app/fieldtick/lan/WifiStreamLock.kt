package app.fieldtick.lan

import android.content.Context
import android.net.wifi.WifiManager
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds a [WifiManager.WIFI_MODE_FULL_LOW_LATENCY] lock while actively streaming over LAN/Wi-Fi
 * to avoid 100–300 ms Wi-Fi power-save latency spikes (survey §3.3).
 */
class WifiStreamLock(
    context: Context,
    private val tag: String = "FieldTick:LanStream",
) : Closeable {
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(WifiManager::class.java)
    private var lock: WifiManager.WifiLock? = null
    private val acquired = AtomicBoolean(false)

    val isHeld: Boolean get() = lock?.isHeld == true

    /** Acquires the low-latency Wi-Fi lock (idempotent). */
    fun acquire() {
        if (!acquired.compareAndSet(false, true)) return
        val wm = wifiManager ?: return
        runCatching {
            val l = lock ?: wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, tag).apply {
                setReferenceCounted(false)
            }.also { lock = it }
            if (!l.isHeld) l.acquire()
        }
    }

    /** Releases the low-latency Wi-Fi lock (idempotent). */
    fun release() {
        if (!acquired.compareAndSet(true, false)) return
        runCatching {
            val l = lock
            if (l != null && l.isHeld) l.release()
        }
    }

    /** Updates lock state from a transport's `onStreamingChanged(active)` callback. */
    fun setStreaming(active: Boolean) {
        if (active) acquire() else release()
    }

    override fun close() = release()
}
