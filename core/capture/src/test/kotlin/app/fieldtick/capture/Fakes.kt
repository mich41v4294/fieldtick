package app.fieldtick.capture

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.NordicUart
import java.util.UUID

/** Deterministic hasher: `#` + 8 hex digits of the value's hash code, so tests can read the code. */
val TestHasher = IdHasher { v -> "#%08x".format(v.trim().uppercase().hashCode()) }

const val NUS_TX = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
const val NUS_RX = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
const val NUS_SVC = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
const val DIS = "0000180a-0000-1000-8000-00805f9b34fb"
fun uuid16(id: Int) = "0000%04x-0000-1000-8000-00805f9b34fb".format(id)

/** A driver that claims advertisements named "Known*" and never creates a connection. */
class KnownDriver(override val experimental: Boolean = false) : DetectorDriver {
    override val id = "known"
    override val displayName = "Known Detector"
    override val vendor = "Example"
    override val sensorKind = DetectorSensorKind.UNKNOWN
    override val links: List<LinkProfile> = listOf(LinkProfile.BleGatt(NordicUart.profile("known")))
    override val matcher = AdvertisementMatcher(namePrefixes = listOf("Known"))
    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection = error("unused in tests")
}

fun registry(experimental: Boolean = false) = DriverRegistry(listOf(KnownDriver(experimental)))

fun ad(name: String?, address: String = "02:00:5E:11:22:33", rssi: Int = -60, services: List<UUID> = emptyList()) =
    Advertisement(address, name, services, rssi = rssi)

/** Records every call so tests can assert that nothing but connect / discover / DIS+GAP reads / subscribe happened. */
class FakeGattPort(
    private val services: List<GattServiceInfo>,
    private val values: Map<String, ByteArray> = emptyMap(),
    private val failConnect: Boolean = false,
    private val notifications: List<Pair<String, ByteArray>> = emptyList(),
    private val mtu: Int = 247,
) : ReadOnlyGattPort {
    val calls = ArrayList<String>()
    var closed = false
    private var listener: RawDataListener? = null

    override suspend fun connect(listener: RawDataListener): Int {
        calls += "connect"
        if (failConnect) throw IllegalStateException("status 133")
        this.listener = listener
        return mtu
    }

    override suspend fun discover(): List<GattServiceInfo> { calls += "discover"; return services }

    override suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray {
        calls += "read:$serviceUuid/$characteristicUuid"
        return values[characteristicUuid] ?: throw IllegalStateException("not readable")
    }

    override suspend fun subscribe(serviceUuid: String, characteristicUuid: String, indicate: Boolean) {
        calls += "subscribe:$characteristicUuid:${if (indicate) "indicate" else "notify"}"
        // Notifications start flowing once subscribed, as on a real peripheral.
        notifications.filter { it.first == characteristicUuid }.forEach { (c, b) -> listener?.onData(c, b) }
    }

    override suspend fun close() { calls += "close"; closed = true }
}

val sampleServices = listOf(
    GattServiceInfo(NUS_SVC, true, listOf(
        GattCharacteristicInfo(NUS_RX, setOf("write", "write_no_response"), 0x0C),
        GattCharacteristicInfo(NUS_TX, setOf("notify"), 0x10, descriptors = listOf(GattDescriptorInfo(uuid16(0x2902)))),
    )),
    GattServiceInfo(DIS, true, listOf(
        GattCharacteristicInfo(uuid16(0x2A24), setOf("read"), 0x02),
        GattCharacteristicInfo(uuid16(0x2A25), setOf("read"), 0x02),
        GattCharacteristicInfo(uuid16(0x2A26), setOf("read"), 0x02),
    )),
    // A vendor characteristic that is readable: must NOT be read (could have side effects).
    GattServiceInfo("0000ffe0-0000-1000-8000-00805f9b34fb", true, listOf(
        GattCharacteristicInfo("0000ffe1-0000-1000-8000-00805f9b34fb", setOf("read", "notify"), 0x12),
    )),
)

fun sampleData(): CaptureData {
    val rec = DetectorCaptureRecorder(CaptureTransport.BLE, nowMs = { 1000 }, wallMs = { 1_700_000_000_000 }, appVersion = "1.0.0")
    rec.start()
    rec.recordAdvertisement(CaptureAdvertisement(0, "Example EX-100", "02:00:5E:11:22:33", -61, listOf(NUS_SVC), mapOf(0x0059 to "0102")))
    rec.setGatt(GattCapture(247, sampleServices))
    rec.recordDeviceInfo(DeviceInfoEntry("gatt:2a24", "Model number", "EX-100", "45582d313030"))
    rec.recordDeviceInfo(DeviceInfoEntry("gatt:2a25", "Serial number", "SN123456", "534e313233343536"))
    rec.recordFrame(app.fieldtick.detector.FrameDirection.IN, NUS_TX, byteArrayOf(0x55, 0xAA.toByte(), 0x03, 0x01, 0x02, 0x03, 0x07))
    rec.addMarker("button_pressed", "short press")
    rec.setNotes("looks fine")
    return rec.snapshot()
}
