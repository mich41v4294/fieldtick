package app.fieldtick.detector.radiacode

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.Channel
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.Chunking
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.KnownFirmware
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.WriteType
import app.fieldtick.protocol.RadiacodeGatt
import app.fieldtick.protocol.RadiacodeTransport
import app.fieldtick.protocol.sim.SimulatedRadiacode
import java.util.UUID

/** RadiaCode 10x/110 GATT layout (cdump/radiacode): one write and one notify characteristic, 18-byte writes. */
val RadiacodeGattProfile = GattProfile(
    name = "RadiaCode",
    serviceUuid = RadiacodeGatt.SERVICE,
    characteristics = listOf(
        CharacteristicSpec(RadiacodeGatt.WRITE_CHAR, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITHOUT_RESPONSE, label = "request"),
        CharacteristicSpec(RadiacodeGatt.NOTIFY_CHAR, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "response"),
    ),
    preferredMtu = 23,
    chunking = Chunking.Fixed(RadiacodeGatt.WRITE_CHUNK),
)

/**
 * RadiaCode USB vendor bulk identifier (cdump/radiacode `transports/usb.py`):
 * VID 0x0483 / PID 0xF123, vendor-specific interface class 0xFF, endpoints OUT 0x01 / IN 0x81.
 * Never matches STM32 CDC (0x02/0x0A) or the STM32 DFU bootloader (0483:DF11).
 */
val RadiacodeUsbId = UsbId(
    vid = 0x0483,
    pid = 0xF123,
    interfaceClass = UsbId.CLASS_VENDOR,
)

/** RadiaCode 10x / 110 raw USB vendor bulk profile. */
val RadiacodeUsbBulkProfile = LinkProfile.UsbBulk(
    name = "RadiaCode USB",
    ids = listOf(RadiacodeUsbId),
    iface = 0,
    epOut = 0x01,
    epIn = 0x81,
    maxPacket = 256,
)

/** RadiaCode 10x / 110 over BLE GATT or raw USB vendor bulk. */
class RadiacodeDriver : DetectorDriver {
    override val id = ID
    override val sensorKind = DetectorSensorKind.SCINTILLATOR
    override val displayName = "RadiaCode"
    override val vendor = "RadiaCode"
    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(RadiacodeGattProfile),
        RadiacodeUsbBulkProfile,
    )
    override val matcher = AdvertisementMatcher(
        serviceUuids = setOf(RadiacodeGatt.SERVICE),
        namePrefixes = RadiacodeGatt.NAME_PREFIXES,
    )
    override val usbMatcher = UsbMatcher(ids = listOf(RadiacodeUsbId))

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        RadiacodeConnection(ID, transport, env, simulated = false, storageKey = ::storageKey)

    /** Bare serial: keeps every key stored before the driver layer valid (backgrounds, spectra). */
    override fun storageKey(serial: String): String = serial

    companion object { const val ID = "radiacode" }
}

/**
 * The built-in simulated RC-110 (demo mode, development). Speaks the real RadiaCode byte protocol
 * over a loopback with the RadiaCode GATT profile; never offered in scans.
 */
class SimulatorDriver(
    private val newSimulator: () -> SimulatedRadiacode = { SimulatedRadiacode() },
) : SimulatedDetectorDriver {
    override val id = ID
    override val sensorKind = DetectorSensorKind.SCINTILLATOR
    override val displayName = "RadiaCode simulator"
    override val vendor = "FieldTick"
    override val links: List<LinkProfile> = listOf(LinkProfile.BleGatt(RadiacodeGattProfile))
    override val matcher = AdvertisementMatcher.NONE
    override val isSimulator = true

    override fun newSimulatorTransport(scope: kotlinx.coroutines.CoroutineScope): DetectorTransport = newTransport()

    /** A fresh loopback transport around a new simulator (Phase 2: what `Target.Simulator` connects to). */
    fun newTransport(sim: SimulatedRadiacode = newSimulator()): LoopbackGattTransport {
        current = sim
        return LoopbackGattTransport(RadiacodeGattProfile, SimulatedRadiacodePeripheral(sim), enforceNotificationSize = true)
    }

    /** The simulator behind the latest transport (the session owns one at a time). */
    @Volatile private var current: SimulatedRadiacode? = null

    override fun setSimulatorQuiet(quiet: Boolean): Boolean {
        val sim = current ?: return false
        sim.quiet = quiet
        return true
    }

    override fun setSimulatorSilent(silent: Boolean): Boolean {
        val sim = current ?: return false
        sim.muted = silent
        return true
    }

    override fun injectSimulatorSpike(factor: Double, durationS: Double): Boolean {
        val sim = current ?: return false
        sim.injectSpike(factor, durationS)
        return true
    }

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        RadiacodeConnection(ID, transport, env, simulated = true, storageKey = ::storageKey)

    /** Same keys as before the driver layer (the simulator's serial is unique). */
    override fun storageKey(serial: String): String = serial

    companion object { const val ID = "simulator" }
}

/** Adapts [SimulatedRadiacode] (a [RadiacodeTransport]) to a GATT peripheral for [LoopbackGattTransport]. */
class SimulatedRadiacodePeripheral(val sim: SimulatedRadiacode) : SimulatedPeripheral {
    override fun attach(link: PeripheralLink) {
        sim.setNotificationHandler { link.notify(RadiacodeGatt.NOTIFY_CHAR, it) }
        // A switched-off detector takes its radio with it.
        sim.onPowerOff = { link.disconnect("detector switched off") }
    }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) = sim.write(chunk)
}

/** Bridges a [DetectorTransport] to the protocol client's [RadiacodeTransport] (BLE GATT or stream/USB bulk). */
internal class RadiacodeTransportAdapter(private val transport: DetectorTransport) : RadiacodeTransport {
    override suspend fun write(chunk: ByteArray) = transport.write(chunk, transport.link.defaultWriteChannel)
    override fun setNotificationHandler(handler: (ByteArray) -> Unit) {
        transport.setInboundHandler {
            if (it.channel is Channel.Stream || it.characteristic == RadiacodeGatt.NOTIFY_CHAR) handler(it.bytes)
        }
    }
}

/**
 * Per-model physics and the bundled firmware table. Sensitivities are the values the app used so far
 * (manufacturer Cs-137 specs); crystal data from the vendor's product pages, to be re-verified.
 */
object RadiacodeModels {
    data class Model(val prefix: String, val profile: DetectorProfile)

    private const val CH = 1024
    private val RANGE = 20.0..3000.0

    val models: List<Model> = listOf(
        Model("RC-103G", DetectorProfile(40.0, "GAGG(Ce)", 1.0, CH, RANGE, 0.074, "manufacturer spec (approx.)")),
        Model("RC-110", DetectorProfile(77.0, "CsI(Tl)", 3.0, CH, RANGE, 0.084, "manufacturer spec (approx.)")),
        Model("RC-103", DetectorProfile(30.0, "CsI(Tl)", 1.0, CH, RANGE, 0.084, "manufacturer spec (approx.)")),
        Model("RC-102", DetectorProfile(30.0, "CsI(Tl)", 1.0, CH, RANGE, null, "assumed like RC-103 (unverified)")),
        Model("RC-101", DetectorProfile(30.0, "CsI(Tl)", 1.0, CH, RANGE, null, "assumed like RC-103 (unverified)")),
    )

    val fallback = DetectorProfile(30.0, null, null, CH, RANGE, null, "unknown model: conservative default")

    /** Model from a serial like `RC-110-000042` (longest prefix first, so RC-103G wins over RC-103). */
    fun modelOf(serial: String): String =
        Regex("^(RC-\\d{3}G?)").find(serial.trim().uppercase())?.value ?: "RadiaCode"

    fun profileFor(model: String): DetectorProfile = models.firstOrNull { model.startsWith(it.prefix) }?.profile ?: fallback

    /**
     * Latest firmware known to FieldTick per model (hand-maintained each release; version numbers and
     * build strings only; never scraped). Builds from ha-radiacode's 4.15 profile table (MIT).
     */
    val latestKnown: List<KnownFirmware> = listOf(
        KnownFirmware("RC-101", "4.15", "Oct 15 2026 10:17:27"),
        KnownFirmware("RC-102", "4.15", "Oct 15 2026 10:17:49"),
        KnownFirmware("RC-103", "4.15", "Oct 15 2026 10:18:10"),
        KnownFirmware("RC-103G", "4.15", "Oct 15 2026 10:18:33"),
        KnownFirmware("RC-110", "4.15", "Oct 15 2026 10:18:57"),
    )

    /** Below this the protocol layer refuses the device. */
    const val MIN_SUPPORTED = "4.8"
    /** Below this: the vendor's 4.14 changelog fixes dose calculation → "update recommended". */
    const val DOSE_FIX = "4.14"

    const val OFFICIAL_APP_PACKAGE = "com.almacode.radiacode"
    const val DOWNLOADS_URL = "https://radiacode.com/downloads"
    const val CHANGELOG_URL = "https://radiacode.com/changelog"
}
