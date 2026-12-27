package app.fieldtick.capture

/*
 * Read-only ports to the radio/USB/network stack. They are deliberately small: none of them has a method that
 * sends application data to the detector. The Android adapters (app/.../capture) implement them; unit tests use
 * fakes that record every call, so "the capture never writes" is an assertion, not a promise.
 */

/** Receives notifications/indications and raw IN data while a capture listens. */
fun interface RawDataListener {
    fun onData(channel: String, bytes: ByteArray)
}

/**
 * GATT client limited to what a passive observer needs. The only write on the wire is the standard CCCD
 * descriptor value ("enable notifications/indications") that [subscribe] implies; that is how a central says
 * "tell me what you send" and it carries no application data.
 */
interface ReadOnlyGattPort {
    /** Connects and returns the negotiated ATT MTU (23 when it was not negotiated). Throws on failure. */
    suspend fun connect(listener: RawDataListener): Int

    /** Service discovery: every service, characteristic and descriptor (descriptor values are not read). */
    suspend fun discover(): List<GattServiceInfo>

    /** Plain GATT read of a readable characteristic. */
    suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray

    /** Enables notifications or indications (CCCD) for one characteristic. */
    suspend fun subscribe(serviceUuid: String, characteristicUuid: String, indicate: Boolean)

    suspend fun close()
}

/** USB device access limited to descriptors and passive IN reads. */
interface ReadOnlyUsbPort {
    /** Reads the descriptors (needs the user's USB permission). The result says what, if anything, was set up. */
    suspend fun describe(): UsbCapture

    /**
     * Opens the data endpoints/port and reports every IN payload to [listener] until cancelled. For serial bridges
     * (CDC-ACM, FTDI, CH34x, CP210x) the standard line setup (baud, 8N1; no DTR/RTS changes) is the only thing the
     * host sends, to the bridge chip, never to the detector's firmware.
     */
    suspend fun listen(listener: RawDataListener)

    suspend fun close()
}

/** Classic Bluetooth (RFCOMM/SPP): connect and read, never write. */
interface ReadOnlySerialPort {
    suspend fun listen(listener: RawDataListener)
    suspend fun close()
}

/** LAN probe: one mDNS record (already in [LanCapture]) plus at most one HEAD/GET to `/` and one TCP connect. */
fun interface LanProbePort {
    suspend fun probe(): LanCapture
}

/** What a capture session talks to. */
sealed interface CaptureSource {
    /** Advertisement seen by the discovery (optional extra sightings arrive through the recorder). */
    data class Ble(val advertisement: CaptureAdvertisement?, val port: ReadOnlyGattPort) : CaptureSource
    data class Classic(val port: ReadOnlySerialPort, val name: String?) : CaptureSource
    data class Usb(val port: ReadOnlyUsbPort) : CaptureSource
    data class Lan(val port: LanProbePort) : CaptureSource
    /** Nothing to connect to (audio, or the user skipped connecting): the discovery facts only. */
    data class Facts(val transport: CaptureTransport, val advertisement: CaptureAdvertisement? = null) : CaptureSource
}
