package app.fieldtick.ble

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.Intent
import java.util.Locale

/**
 * Session-log lines about what else the phone's Bluetooth radio is doing (other devices connecting or disconnecting,
 * audio playing), so a bug report shows the context of a detector link that went quiet. Privacy: other devices appear
 * only by an ephemeral label (#1, #2, ...) kept in memory for the life of this object, never by address, name or a hash
 * of either; only the transport, a coarse device type, the major class and the bond state are logged. Nothing here is
 * persisted; the lines go to the session log (and its logcat copy) like every other connection line.
 *
 * Lines are rate limited: identical lines within [COALESCE_MS] collapse into one, at most [MAX_LINES_PER_MINUTE] are
 * written per minute (the rest is counted and reported). The last [RING_MS] of events are kept for [contextBeforeStall].
 * One instance per transport (= per connection attempt); not thread-safe by itself, so entry points are synchronized.
 */
internal class BtContextLog(
    private val nowMs: () -> Long,
    private val musicActive: () -> Boolean?,
    private val write: (String) -> Unit,
) {
    private class Known(val label: Int, var upAtMs: Long = -1)
    private class Event(val atMs: Long, val text: String)

    private val known = LinkedHashMap<String, Known>()
    private var nextLabel = 1
    private val ring = ArrayDeque<Event>()
    private val written = ArrayDeque<Long>()
    private var suppressed = 0
    private val lastWrittenAt = HashMap<String, Long>()
    private var lastMusic: Boolean? = null

    /** Handles an ACL or A2DP broadcast. [detectorAddress] is the detector's own link (logged as such, not labelled). */
    @Synchronized
    fun onIntent(i: Intent, detectorAddress: String?, device: BluetoothDevice?) {
        val addr = runCatching { device?.address }.getOrNull()
        val own = addr != null && addr == detectorAddress
        when (i.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val up = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
                val transport = when (i.getIntExtra("android.bluetooth.device.extra.TRANSPORT", 0)) {
                    1 -> "classic"
                    2 -> "LE"
                    else -> "?"
                }
                if (own) {
                    event("the detector ${if (up) "connected" else "disconnected"} ($transport link)", ring = false)
                } else {
                    val k = labelFor(addr)
                    val label = k?.let { "#${it.label}" } ?: "#?"
                    val now = nowMs()
                    if (up) {
                        k?.upAtMs = now
                        event("another device $label connected ($transport link, ${describe(device)})")
                    } else {
                        val dur = k?.upAtMs?.takeIf { it >= 0 }?.let { ", after ${seconds(now - it)}" }.orEmpty()
                        k?.upAtMs = -1
                        event("another device $label disconnected ($transport link$dur)")
                    }
                }
            }
            BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED -> {
                val playing = i.getIntExtra(BluetoothA2dp.EXTRA_STATE, -1) == BluetoothA2dp.STATE_PLAYING
                event("audio playing ${yn(playing)} (A2DP)")
            }
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = when (i.getIntExtra(BluetoothA2dp.EXTRA_STATE, -1)) {
                    2 -> "connected"
                    0 -> "disconnected"
                    else -> return
                }
                val label = if (own) "the detector" else labelFor(addr)?.let { "#${it.label}" } ?: "#?"
                event("audio device $label $state (A2DP)")
            }
            else -> return
        }
        sampleMusic()
    }

    /** Logs "music active" when it changed since the last sample (first sample included). No app identity is read. */
    @Synchronized
    fun sampleMusic() {
        val m = musicActive() ?: return
        if (m == lastMusic) return
        lastMusic = m
        event("music active on this phone: ${yn(m)}")
    }

    /** Writes the one "context before stall:" line: the events of the last [RING_MS] plus the music state now. */
    @Synchronized
    fun contextBeforeStall() {
        val now = nowMs()
        prune(now)
        val events = ring.map { "${it.text} ${seconds(now - it.atMs)} earlier" }
        val music = musicActive()?.let { "music active now: ${yn(it)}" }
        val parts = (events.takeLast(MAX_STALL_EVENTS).ifEmpty { listOf("no other Bluetooth events") } + listOfNotNull(music))
        val omitted = events.size - MAX_STALL_EVENTS
        val tail = if (omitted > 0) " (+$omitted older)" else ""
        // Always written: the stall summary is one line per stall and bypasses the per-minute cap.
        write("Bluetooth: context before stall: ${parts.joinToString("; ")}$tail")
    }

    @Synchronized
    fun clear() {
        known.clear()
        ring.clear()
        written.clear()
        suppressed = 0
        lastWrittenAt.clear()
        lastMusic = null
    }

    private fun labelFor(address: String?): Known? {
        if (address == null) return null
        known[address]?.let { return it }
        if (known.size >= MAX_LABELS) known.remove(known.keys.first())
        return Known(nextLabel++).also { known[address] = it }
    }

    /** Coarse facts only: bond state and major device class. */
    @android.annotation.SuppressLint("MissingPermission") // every call is wrapped in runCatching (SecurityException without BLUETOOTH_CONNECT)
    private fun describe(d: BluetoothDevice?): String {
        if (d == null) return "unknown device"
        val bond = if (runCatching { d.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) "bonded" else "unbonded"
        val type = when (runCatching { d.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)) {
            BluetoothDevice.DEVICE_TYPE_CLASSIC -> "classic"
            BluetoothDevice.DEVICE_TYPE_LE -> "LE-only"
            BluetoothDevice.DEVICE_TYPE_DUAL -> "dual-mode"
            else -> "type unknown"
        }
        val major = runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull()
        val cls = when (major) {
            null -> "class unknown"
            BluetoothClass.Device.Major.PHONE -> "phone"
            BluetoothClass.Device.Major.COMPUTER -> "computer"
            BluetoothClass.Device.Major.AUDIO_VIDEO -> "audio"
            BluetoothClass.Device.Major.WEARABLE -> "wearable"
            BluetoothClass.Device.Major.PERIPHERAL -> "peripheral"
            BluetoothClass.Device.Major.HEALTH -> "health"
            BluetoothClass.Device.Major.IMAGING -> "imaging"
            BluetoothClass.Device.Major.TOY -> "toy"
            else -> "class other"
        }
        return "$bond, $type, $cls"
    }

    private fun event(text: String, ring: Boolean = true) {
        val now = nowMs()
        if (ring) {
            this.ring.addLast(Event(now, text))
            prune(now)
        }
        if (now - (lastWrittenAt[text] ?: Long.MIN_VALUE / 2) < COALESCE_MS) return
        lastWrittenAt[text] = now
        if (lastWrittenAt.size > 64) lastWrittenAt.entries.removeAll { now - it.value >= COALESCE_MS }
        while (written.isNotEmpty() && now - written.first() >= WINDOW_MS) written.removeFirst()
        if (written.size >= MAX_LINES_PER_MINUTE) {
            suppressed++
            return
        }
        if (suppressed > 0) {
            write("Bluetooth: $suppressed context lines suppressed (rate limit)")
            suppressed = 0
            written.addLast(now)
            if (written.size >= MAX_LINES_PER_MINUTE) { suppressed++; return }
        }
        written.addLast(now)
        write("Bluetooth: $text")
    }

    private fun prune(now: Long) {
        while (ring.isNotEmpty() && now - ring.first().atMs > RING_MS) ring.removeFirst()
    }

    private fun yn(b: Boolean) = if (b) "yes" else "no"
    private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1f\u00A0s", ms / 1000.0)

    companion object {
        const val COALESCE_MS = 2_000L
        const val RING_MS = 60_000L
        const val WINDOW_MS = 60_000L
        const val MAX_LINES_PER_MINUTE = 30
        const val MAX_LABELS = 16
        const val MAX_STALL_EVENTS = 8
    }
}
