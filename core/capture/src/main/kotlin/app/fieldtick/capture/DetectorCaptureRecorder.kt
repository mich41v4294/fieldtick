package app.fieldtick.capture

import app.fieldtick.codec.toHex
import app.fieldtick.detector.Channel
import app.fieldtick.detector.FrameDirection
import app.fieldtick.detector.RawFrameTap

/**
 * Collects everything a capture learns about one detector, with hard bounds: per channel, in total, a frame count,
 * a duration cap. Thread-safe (notifications arrive on binder threads). The recorder only *stores*; it has no way
 * to talk to a device, which is what makes the read-only guarantee easy to audit.
 *
 * [nowMs] is a monotonic millisecond clock; every timestamp in the result is relative to [start].
 */
class DetectorCaptureRecorder(
    private val transport: CaptureTransport,
    private val limits: CaptureLimits = CaptureLimits(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val appVersion: String = "",
) {
    private val lock = Any()
    private var t0: Long = -1
    private val advertisements = ArrayList<CaptureAdvertisement>()
    private var gatt: GattCapture? = null
    private var usb: UsbCapture? = null
    private var lan: LanCapture? = null
    private val deviceInfo = ArrayList<DeviceInfoEntry>()
    private val frames = ArrayList<CaptureFrame>()
    private val markers = ArrayList<CaptureMarker>()
    private val errors = ArrayList<String>()
    private val truncated = LinkedHashSet<String>()
    private val bytesByChannel = HashMap<String, Int>()
    private var totalBytes = 0
    private var notes = ""
    private var knownDriverId: String? = null
    private var userModelHint: String? = null
    private var createdWall = wallMs()

    /** Starts the clock; calling it again is a no-op. */
    fun start() = synchronized(lock) {
        if (t0 < 0) {
            t0 = nowMs()
            createdWall = wallMs()
        }
    }

    /** Milliseconds since [start] (0 before it). */
    fun elapsedMs(): Long = synchronized(lock) { if (t0 < 0) 0 else (nowMs() - t0).coerceAtLeast(0) }

    /** True once the duration cap has passed: the session must stop listening. */
    fun expired(): Boolean = elapsedMs() >= limits.maxDurationMs

    val frameCount: Int get() = synchronized(lock) { frames.size }
    val byteCount: Int get() = synchronized(lock) { totalBytes }
    val isTruncated: Boolean get() = synchronized(lock) { truncated.isNotEmpty() }

    fun recordAdvertisement(ad: CaptureAdvertisement) = synchronized(lock) {
        ensureStarted()
        val stamped = ad.copy(tMs = elapsedUnlocked())
        // Keep the first sighting plus every sighting that carries something new (name, services, payload).
        val last = advertisements.lastOrNull()
        val novel = last == null || last.copy(tMs = 0, rssi = null) != stamped.copy(tMs = 0, rssi = null)
        if (!novel) return@synchronized
        if (advertisements.size >= limits.maxAdvertisements) truncated += "advertisements" else advertisements += stamped
    }

    fun setGatt(value: GattCapture) = synchronized(lock) { gatt = value }
    fun setUsb(value: UsbCapture) = synchronized(lock) { usb = value }
    fun setLan(value: LanCapture) = synchronized(lock) { lan = value }
    fun addLanProbe(probe: LanProbe) = synchronized(lock) {
        val cur = lan ?: return@synchronized
        lan = cur.copy(probes = cur.probes + probe)
    }

    fun recordDeviceInfo(entry: DeviceInfoEntry) = synchronized(lock) { deviceInfo += entry }
    fun setKnownDriver(id: String?) = synchronized(lock) { knownDriverId = id }
    fun setUserModelHint(hint: String?) = synchronized(lock) { userModelHint = hint?.trim()?.take(80)?.ifEmpty { null } }
    fun setNotes(text: String) = synchronized(lock) { notes = text.take(limits.maxNoteChars) }

    /** A plain-language problem; keep it free of identifiers (the exporter redacts anyway). */
    fun addError(message: String) = synchronized(lock) { if (errors.size < 20) errors += message.take(300) }

    /**
     * Stores one payload. Returns false when it was dropped (cap reached); the cap that hit is listed in
     * [CaptureData.truncated]. Payloads above [CaptureLimits.maxFrameBytes] are cut and flagged.
     */
    fun recordFrame(direction: FrameDirection, channel: String, bytes: ByteArray): Boolean = synchronized(lock) {
        ensureStarted()
        if (elapsedUnlocked() > limits.maxDurationMs) {
            truncated += "duration"
            return false
        }
        if (frames.size >= limits.maxFrames) {
            truncated += "frames"
            return false
        }
        var payload = bytes
        if (payload.size > limits.maxFrameBytes) {
            payload = payload.copyOf(limits.maxFrameBytes)
            truncated += "frame_size"
        }
        val perChannel = bytesByChannel.getOrDefault(channel, 0)
        if (perChannel + payload.size > limits.maxStreamBytes) {
            truncated += "stream:$channel"
            return false
        }
        if (totalBytes + payload.size > limits.maxTotalBytes) {
            truncated += "total"
            return false
        }
        bytesByChannel[channel] = perChannel + payload.size
        totalBytes += payload.size
        frames += CaptureFrame(elapsedUnlocked(), direction, channel, payload.toHex())
        true
    }

    /** Frame tap for traffic that crosses a driver's transport (see [app.fieldtick.detector.TappingTransport]). */
    val tap: RawFrameTap = RawFrameTap { direction, channel, bytes ->
        recordFrame(direction, channelName(channel), bytes)
    }

    /** Marker for a guided action. Capped at [CaptureLimits.maxMarkers]; the note is cut to a sentence or two. */
    fun addMarker(kind: String, note: String = ""): CaptureMarker? = synchronized(lock) {
        ensureStarted()
        if (markers.size >= limits.maxMarkers) {
            truncated += "markers"
            return@synchronized null
        }
        CaptureMarker(elapsedUnlocked(), kind.trim().take(60).ifEmpty { "marker" }, note.trim().take(300)).also { markers += it }
    }

    fun snapshot(outcome: CaptureOutcome = CaptureOutcome.COMPLETE): CaptureData = synchronized(lock) {
        CaptureData(
            transport = transport,
            createdAtWallMs = createdWall,
            appVersion = appVersion,
            durationMs = elapsedUnlocked(),
            outcome = outcome,
            advertisements = advertisements.toList(),
            gatt = gatt,
            usb = usb,
            lan = lan,
            deviceInfo = deviceInfo.toList(),
            frames = frames.toList(),
            markers = markers.toList(),
            notes = notes,
            truncated = truncated.toSet(),
            errors = errors.toList(),
            knownDriverId = knownDriverId,
            userModelHint = userModelHint,
        )
    }

    private fun ensureStarted() {
        if (t0 < 0) {
            t0 = nowMs()
            createdWall = wallMs()
        }
    }

    private fun elapsedUnlocked(): Long = if (t0 < 0) 0 else (nowMs() - t0).coerceAtLeast(0)

    companion object {
        fun channelName(channel: Channel): String = when (channel) {
            is Channel.Gatt -> channel.uuid.toString()
            Channel.Stream -> "stream"
        }

        fun usbChannel(endpointAddress: Int): String = "ep:0x%02x".format(endpointAddress)
    }
}
