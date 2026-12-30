package app.fieldtick.detector.scinticore

import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.Parity
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import kotlinx.coroutines.CoroutineScope

/**
 * Shared driver-level facts of the ScintiCore V1 (OK1GAL) family.
 *
 * Neither link (WIM BLE nor DPU UART) reports a firmware version, a serial number or an in-app
 * firmware update path, so identity falls back to the transport's own address and the update path
 * stays [app.fieldtick.detector.FirmwareUpdatePath.Unknown] with an explanatory note. Updates are
 * done over USB with vendor tooling (RP2040 BOOTSEL/UF2 for the DPU, Espressif tools for the WIM);
 * FieldTick deliberately does not implement them (see docs/drivers/SCINTICORE.md).
 */
object ScintiCoreCommon {
    const val MODEL = "ScintiCore V1"
    const val VENDOR = "ScintiCore"

    /** No link reports a firmware version; identity shows this instead of inventing one. */
    const val FIRMWARE_UNREPORTED = "unreported"

    /**
     * Placeholder Cs-137 sensitivity (cps per µSv/h) used only for the app's derived-dose fallback
     * and σ statistics. The device computes its own µSv/h from the coefficients in the SiPM carrier
     * EEPROM (not readable over either link), so this number is never claimed as the unit's
     * calibration. Same value the simulator uses, so simulations stay self-consistent.
     */
    const val CPS_PER_MICRO_SV_H = 30.0

    const val NOMINAL_INTERVAL_MS = 1_000L
    const val REPLY_TIMEOUT_MS = 2_000L
    const val READ_TIMEOUT_MS = 3_000L

    /**
     * After a BLE calibration write: the WIM re-reads `$REM`/`$REO` from the DPU about once a second (on
     * every other 500 ms tick) and forwards `$SEO`/`$SEM` asynchronously, so a read of characteristic
     * 0004 reflects the DPU only after a couple of refresh cycles.
     */
    const val CALIBRATION_VERIFY_DELAY_MS = 3_000L

    /** A full 4096-channel transfer: ≈0.5 s at MTU 512, ≈15 s at the 23-byte MTU floor. */
    const val SPECTRUM_TIMEOUT_MS = 30_000L

    /** Shown in firmware information / diagnostics instead of an update path. */
    const val UPDATE_PATH_NOTE =
        "No firmware update over BLE or the DPU UART: the DPU (RP2040) is flashed over its USB-C port " +
            "(BOOTSEL/UF2) and the WIM (ESP32-C6) with Espressif flashing tools over USB — see the " +
            "ScintiCore_V1 repository. FieldTick does not implement an in-app update for this device."
}

/**
 * ScintiCore V1 dosimeter/gamma spectrometer (OK1GAL), in both supported modes:
 *
 * 1. **WIM BLE** — the Wireless Interface Module (ESP32-C6) over the real vendor GATT service
 *    `555a0001-…`: 1 Hz telemetry pushes, hardware stats, detector/UI config, spectrum
 *    request/chunked transfers, clear, click stream, graceful power-off.
 * 2. **DPU serial** — the Digital Processing Unit (RP2040) directly, without the WIM, over its
 *    3.3 V TTL UART0 (FPC2 or the RS-485 interface board) through any USB-serial adapter:
 *    polling `$RCS`/`$RDS`/`$RDT`, 32 × 128-channel `$RHB` histogram blocks, `$SCH` clear,
 *    buzzer/vibrator/click/peripheral and energy-calibration configuration.
 *
 * The DPU's own USB-C port is a *separate* ASCII debug/calibration CLI (not this protocol), so the
 * USB serial profile lists generic adapter chips — all of them ambiguous shared IDs, hence
 * [usbMatcher] is [UsbMatcher.NONE] and the user picks the device explicitly (never auto-claimed).
 *
 * Supported (read-mostly; sound and confirmed calibration writes only), hardware validation pending: the
 * protocol was checked command by command against both the upstream documents and the WIM/DPU firmware
 * source and is covered by simulator tests, but no physical ScintiCore unit has been tested yet.
 */
class ScintiCoreDriver : DetectorDriver {
    override val id = ID
    override val sensorKind = DetectorSensorKind.SCINTILLATOR
    override val displayName = "ScintiCore"
    override val vendor = ScintiCoreCommon.VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(ScintiCoreWim.profile()),
        DPU_SERIAL_PROFILE,
    )

    /** Name "ScintiCore" (+ service UUID when present); the advertisement carries no UUID itself. */
    override val matcher = ScintiCoreWim.matcher

    /** Generic USB-serial adapters are shared chips — never auto-claim; explicit user choice only. */
    override val usbMatcher: UsbMatcher = UsbMatcher.NONE

    override val experimental: Boolean = false

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection = when (transport.link) {
        is LinkProfile.BleGatt -> ScintiCoreBleConnection(transport, env, ::storageKey)
        is LinkProfile.UsbSerial -> ScintiCoreSerialConnection(transport, env, ::storageKey)
        else -> throw IllegalArgumentException("ScintiCore supports BLE (WIM) and USB serial (DPU UART), got ${transport.link.name}")
    }

    companion object {
        const val ID = "scinticore"

        /**
         * DPU UART0 via a USB-serial adapter, 115200 8N1 (the boot default; `$SBR` can change it,
         * which FieldTick does not do — a baud switch would desynchronise the open transport).
         * The listed IDs are deliberately the *ambiguous* generic chips; none is auto-claimed.
         * The DPU's own USB-C (RP2040 CDC `2E8A:000A`) is intentionally absent: that port serves the
         * ASCII debug CLI, not the binary protocol.
         */
        val DPU_SERIAL_PROFILE = LinkProfile.UsbSerial(
            name = "ScintiCore DPU UART (USB serial adapter)",
            ids = listOf(
                UsbId(0x1A86, 0x7523, UsbId.CLASS_VENDOR), // QinHeng CH340
                UsbId(0x1A86, 0x55D4, UsbId.CLASS_VENDOR), // QinHeng CH9102
                UsbId(0x10C4, 0xEA60, UsbId.CLASS_VENDOR), // Silicon Labs CP210x
                UsbId(0x0403, 0x6001, UsbId.CLASS_VENDOR), // FTDI FT232R
                UsbId(0x0403, 0x6015, UsbId.CLASS_VENDOR), // FTDI FT230X
                UsbId(0x067B, 0x2303, UsbId.CLASS_VENDOR), // Prolific PL2303
            ),
            baud = ScintiCoreProtocol.DEFAULT_BAUD,
            dataBits = 8,
            parity = Parity.NONE,
            stopBits = 1,
            openDelayMs = 150,
            flushOnOpen = true,
        )
    }
}

/**
 * Developer-mode simulator of the ScintiCore WIM BLE protocol ([ScintiCoreWimSimulator] behind a
 * loopback at MTU 512): 1 Hz telemetry, readable/writable config characteristics, MTU-aware chunked
 * spectrum transfers with the firmware's 15 ms pacing, click stream and graceful power-off. Its
 * identity is keyed `scinticore-sim:SC-000042` and flagged simulated, never mixed with a real unit.
 */
class ScintiCoreSimulatorDriver : SimulatedDetectorDriver {
    override val id = ID
    override val sensorKind = DetectorSensorKind.SCINTILLATOR
    override val displayName = "ScintiCore simulator"
    override val vendor = "FieldTick"
    override val links: List<LinkProfile> = listOf(LinkProfile.BleGatt(ScintiCoreWim.profile()))
    override val matcher = AdvertisementMatcher.NONE
    override val experimental = true

    override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport =
        LoopbackGattTransport(
            (links.first() as LinkProfile.BleGatt).gatt,
            ScintiCoreWimSimulator(scope),
            mtu = 512,
            peerAddress = "SC-000042",
        )

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection {
        val conn = ScintiCoreBleConnection(transport, env, ::storageKey, driverId = ID, simulated = true)
        // Tie the simulator's lifetime to the connection: when the session tears the connection
        // down (normal stop, reconnect or failure), the loopback link drops and the peripheral
        // detaches, stopping the 1 Hz push loop — otherwise it would run for the process lifetime.
        return if (transport is LoopbackGattTransport) TransportOwningConnection(conn, transport) else conn
    }

    companion object {
        const val ID = "scinticore-sim"
    }
}

/**
 * A [DetectorConnection] that also owns its [LoopbackGattTransport]'s lifetime: [close] closes the
 * transport (dropping the link and [detaching][app.fieldtick.detector.SimulatedPeripheral.detach]
 * the peripheral), which stops push-style simulators. Only the ScintiCore simulator needs this —
 * it is the app's only push-style [app.fieldtick.detector.SimulatedDetectorDriver].
 */
private class TransportOwningConnection(
    private val delegate: DetectorConnection,
    private val transport: LoopbackGattTransport,
) : DetectorConnection by delegate {
    override suspend fun close() {
        delegate.close()
        transport.close()
    }
}