package app.fieldtick.detector.raysid

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.Bonding
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.Chunking
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.WriteType

/**
 * Raysid (IN-NEW) wireless gamma spectrometer. Push device: after the HELLO it streams CPS/dose
 * (0x17) and status (0x02) frames; spectra come as compressed fragments after a 0x3E request.
 * Protocol: [RaysidProtocol]; sources, licences and open questions: docs/drivers/RAYSID.md.
 */
class RaysidDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Raysid"
    override val vendor = VENDOR
    override val links: List<LinkProfile> = listOf(LinkProfile.BleGatt(PROFILE))
    override val matcher = MATCHER

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        RaysidConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "raysid"
        const val VENDOR = "IN-NEW"
        const val MODEL = "Raysid"
        /** Official Android app (Google Play listing "Raysid App"). */
        const val OFFICIAL_APP_PACKAGE = "pl.in_new.raysid"
        const val PRODUCT_URL = "https://raysid.com/"
        const val MANUAL_URL = "https://raysid.com/manual.html"
        /** Used when the device exposes neither a Device Information serial nor a GAP name. */
        const val UNKNOWN = "unknown"

        /**
         * Microchip/ISSC Transparent UART. Writes with response (LuRaCs `response=True`); neither
         * client requests a larger MTU and raysid-app logs 20-byte notifications, so 23 is kept.
         * Device Information and the GAP name are optional reads for identity.
         */
        val PROFILE = GattProfile(
            name = "Raysid (Microchip Transparent UART)",
            serviceUuid = RaysidProtocol.SERVICE,
            characteristics = listOf(
                CharacteristicSpec(RaysidProtocol.TX_WRITE, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "Transparent UART TX"),
                CharacteristicSpec(RaysidProtocol.RX_NOTIFY, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "Transparent UART RX"),
            ),
            preferredMtu = 23,
            chunking = Chunking.MtuPayload,
            bonding = Bonding.NONE,
            extraServices = mapOf(
                GattProfile.DEVICE_INFORMATION_SERVICE to GattProfile.DEVICE_INFORMATION,
                GattProfile.uuid16(0x1800) to listOf(
                    CharacteristicSpec(RaysidProtocol.GAP_DEVICE_NAME, setOf(CharacteristicRole.READ), required = false, label = "Device Name"),
                ),
            ),
        )

        /**
         * The Transparent UART service is shared by every Microchip BM70/RN487x product, so it is
         * only a generic service: a match needs the "Raysid" name.
         */
        val MATCHER = AdvertisementMatcher(
            genericServiceUuids = setOf(RaysidProtocol.SERVICE),
            namePrefixes = listOf("Raysid"),
        )

        /**
         * Manufacturer data (raysid.com, raysid.com/manual.html): 5 cm³ CsI(Tl), 200 cps per µSv/h
         * (Cs-137), 25 keV–3 MeV, 200/600/1800 channels. Resolution not published.
         */
        val DETECTOR_PROFILE = DetectorProfile(
            cpsPerMicroSvH = 200.0,
            sensor = "CsI(Tl)",
            sensorVolumeCm3 = 5.0,
            channels = RaysidProtocol.FULL_CHANNELS,
            energyRangeKeV = 25.0..3000.0,
            resolutionAt662 = null,
            source = "Manufacturer specification (raysid.com, raysid.com/manual.html): 200 cps per µSv/h for Cs-137, " +
                "5 cm³ CsI(Tl), 25 keV–3 MeV, 1800 channels. Not verified with a check source.",
        )

        val CAPABILITIES = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.BATTERY, Capability.TEMPERATURE,
                Capability.SPECTRUM, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO, Capability.RSSI,
            ),
            nominalReadingIntervalMs = RaysidProtocol.NOMINAL_INTERVAL_MS,
            spectrum = SpectrumInfo(channels = RaysidProtocol.FULL_CHANNELS, calibrationDegree = 1),
        )

        /** Linear `E = 0.446 keV × channel` from raysid-app (Cs-137 at ~ch 1485). Approximate. */
        val CALIBRATION = listOf(0.0, RaysidProtocol.KEV_PER_CHANNEL)
    }
}
