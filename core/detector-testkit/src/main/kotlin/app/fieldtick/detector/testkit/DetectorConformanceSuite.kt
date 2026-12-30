package app.fieldtick.detector.testkit

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.ConfirmationRequiredException
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.transportKind
import app.fieldtick.detector.UnsupportedCapabilityException
import app.fieldtick.detector.UsbId
import app.fieldtick.model.chart.Series
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * One simulated detector for one test, driven by virtual time.
 *
 * Implementations wrap the driver's simulator in a transport (normally a
 * [app.fieldtick.detector.LoopbackGattTransport] for BLE GATT drivers or a
 * [LoopbackStreamTransport] for serial/USB/SPP/LAN/Audio drivers).
 */
interface SimulatedDetector {
    val transport: DetectorTransport

    /** What the device advertises over BLE; null for simulators or non-BLE endpoints. */
    val advertisement: Advertisement?

    /** Non-BLE discovered endpoint (USB/SPP/LAN/Audio) when testing non-BLE matching; defaults to [advertisement]. */
    val endpoint: DiscoveredEndpoint? get() = advertisement?.let(DiscoveredEndpoint::Ble)

    /** The true count rate the simulator produces, cps; null skips the unit-sanity check. */
    val trueCps: Double?

    /** The link drops: the transport must report a terminal [app.fieldtick.detector.TransportEvent]. */
    fun dropLink()

    /** Delivers random bytes as inbound data. */
    fun injectGarbage(bytes: ByteArray)

    /** Makes the next reply/frame arrive incomplete. Returns false if the simulator can't. */
    fun truncateNextFrame(): Boolean
}

/**
 * The conformance kit every driver must pass. Subclass it in the driver module's tests:
 *
 * ```kotlin
 * class MyDriverConformanceTest : DetectorConformanceSuite() {
 *     override val driver = MyDriver()
 *     override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = MySimulatedDetector(clock, scope)
 * }
 * ```
 *
 * All tests run under `runTest` virtual time: [newDetector] must take time only from [clock] and
 * launch any periodic work (push devices) in [scope].
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class DetectorConformanceSuite {
    abstract val driver: DetectorDriver

    abstract fun newDetector(clock: DetectorClock, scope: CoroutineScope): SimulatedDetector

    /** Link profile under test; defaults to the driver's first declared link. */
    open val linkProfile: LinkProfile get() = driver.links.first()

    /** How long to stream in the data tests. */
    open val streamMs: Long = 20_000

    /** Allowed relative deviation of the median cps from [SimulatedDetector.trueCps]. */
    open val cpsTolerance: Double = 0.4

    /** Runs the suite with the user's opt-in to experimental driver features. */
    open val experimentalFeatures: Boolean = false

    /**
     * False for drivers that are never found by a BLE scan although they are real devices (the audio
     * input reads the phone's microphone or a cable). They are checked like simulators: their matcher
     * must not claim BLE advertisements. Until WP-0 adds per-link discovery this is the only
     * BLE-specific test in the kit.
     */
    open val discoveredByBleScan: Boolean = true

    // ---- harness -------------------------------------------------------------------------------

    protected class Rig(val device: SimulatedDetector, val connection: DetectorConnection, val log: MutableList<String>)

    protected fun TestScope.clock(): DetectorClock = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = WALL_BASE + testScheduler.currentTime
    }

    protected fun TestScope.rig(): Rig {
        val log = mutableListOf<String>()
        val device = newDetector(clock(), backgroundScope)
        val conn = driver.create(device.transport, DriverEnvironment(clock(), experimentalFeatures = experimentalFeatures, log = { log += it }))
        return Rig(device, conn, log)
    }

    protected suspend fun TestScope.connected(): Rig = rig().also { it.connection.handshake() }

    protected class Collected(val events: MutableList<DetectorEvent> = mutableListOf(), var failure: Throwable? = null, var job: Job? = null) {
        val readings: List<DetectorEvent.Reading> get() = events.filterIsInstance<DetectorEvent.Reading>()
    }

    protected fun TestScope.collect(c: DetectorConnection): Collected {
        val out = Collected()
        out.job = backgroundScope.launch {
            try {
                c.events().collect { out.events += it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                out.failure = e
            }
        }
        return out
    }

    protected fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun conformanceTest(body: suspend TestScope.() -> Unit) = runTest(timeout = 120.seconds) { body() }

    // ---- static checks ---------------------------------------------------------------------------

    @Test
    fun driverMetadataIsCoherent() {
        val kind = driver.defaultTransportKind
        assertWithMessage("driver must declare a default transport family").that(kind).isNotNull()
        if (!driver.isSimulator) {
            assertWithMessage("default transport family must be one of the driver's links")
                .that(driver.links.map { it.transportKind }).contains(kind)
        }
        driver.minPollPeriodMs?.let { period ->
            assertWithMessage("minPollPeriodMs is for HTTP-poll drivers").that(driver.links.any { it is LinkProfile.HttpPoll }).isTrue()
            assertThat(period).isAtLeast(1L)
        }
    }

    @Test
    fun linkProfilesAreValid() {
        assertWithMessage("driver must declare at least one link profile").that(driver.links).isNotEmpty()
        for (link in driver.links) {
            assertWithMessage("link profile '${link.name}' problems").that(link.validate()).isEmpty()
        }
        assertWithMessage("selected link profile problems").that(linkProfile.validate()).isEmpty()
        assertThat(driver.id).matches("[a-z][a-z0-9_-]*")
        assertThat(driver.displayName).isNotEmpty()
        assertThat(driver.storageKey("X")).isNotEmpty()
    }

    @Test
    fun endpointIsRecognisedAndStrangersAreNot() = conformanceTest {
        val device = rig().device
        if (driver.isSimulator || !discoveredByBleScan) {
            assertThat(driver.matcher.match(Advertisement("00:00:00:00:00:00", "RC-110-000001"))).isEqualTo(MatchConfidence.NONE)
            return@conformanceTest
        }
        when (val ep = device.endpoint) {
            is DiscoveredEndpoint.Ble -> {
                assertThat(driver.matcher.match(ep.advertisement)).isNotEqualTo(MatchConfidence.NONE)
                assertThat(driver.matcher.match(Advertisement("11:22:33:44:55:66", "Mi Smart Band 8"))).isEqualTo(MatchConfidence.NONE)
                assertThat(driver.matcher.match(Advertisement("11:22:33:44:55:66", null))).isEqualTo(MatchConfidence.NONE)
                // A shared service (Nordic UART) without the device's name must not be claimed.
                assertWithMessage("bare Nordic UART advertisement claimed")
                    .that(driver.matcher.match(Advertisement("11:22:33:44:55:66", "ESP32-UART", listOf(app.fieldtick.detector.NordicUart.SERVICE))))
                    .isEqualTo(MatchConfidence.NONE)
            }
            is DiscoveredEndpoint.Usb -> {
                assertThat(driver.usbMatcher.match(ep)).isNotEqualTo(MatchConfidence.NONE)
                // Generic/ambiguous USB chips must never be auto-claimed.
                val ch340 = DiscoveredEndpoint.Usb("ch340", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR))
                val dfu = DiscoveredEndpoint.Usb("dfu", 0x0483, 0xDF11, setOf(UsbId.CLASS_VENDOR))
                assertThat(driver.usbMatcher.match(ch340)).isEqualTo(MatchConfidence.NONE)
                assertThat(driver.usbMatcher.match(dfu)).isEqualTo(MatchConfidence.NONE)
            }
            is DiscoveredEndpoint.Spp -> {
                assertThat(driver.sppMatcher.match(ep)).isNotEqualTo(MatchConfidence.NONE)
                assertThat(driver.sppMatcher.match(DiscoveredEndpoint.Spp("11:22:33:44:55:66", "JBL Flip 6"))).isEqualTo(MatchConfidence.NONE)
            }
            is DiscoveredEndpoint.Lan -> {
                assertThat(driver.nsdMatcher.match(ep)).isNotEqualTo(MatchConfidence.NONE)
                assertThat(driver.nsdMatcher.match(DiscoveredEndpoint.Lan("192.0.2.1", 80, "_printer._tcp", "LaserJet"))).isEqualTo(MatchConfidence.NONE)
            }
            is DiscoveredEndpoint.Audio -> Unit // audio inputs are user-configured, never auto-claimed
            null -> assertWithMessage("non-simulator device must provide an endpoint or advertisement").fail()
        }
    }

    // ---- handshake -------------------------------------------------------------------------------

    @Test
    fun handshakeYieldsCompleteIdentityCapabilitiesAndProfile() = conformanceTest {
        val r = rig()
        val h = r.connection.handshake()
        with(h.identity) {
            assertThat(driverId).isEqualTo(driver.id)
            assertThat(vendor).isNotEmpty()
            assertThat(model).isNotEmpty()
            assertThat(serial).isNotEmpty()
            assertThat(firmware).isNotEmpty()
            assertThat(storageKey).isEqualTo(driver.storageKey(serial))
            assertThat(simulated).isEqualTo(driver.isSimulator || simulated)
        }
        // The per-unit sensor kind is always answerable, and never less specific than a declared driver default.
        val unitSensor = driver.sensorKindFor(h.identity)
        if (driver.sensorKind != DetectorSensorKind.UNKNOWN) {
            assertWithMessage("sensorKindFor must not drop a declared driver sensor kind").that(unitSensor).isNotEqualTo(DetectorSensorKind.UNKNOWN)
        }
        assertThat(h.capabilities.supported).isNotEmpty()
        assertThat(h.capabilities.supported).containsAtLeastElementsIn(h.capabilities.experimental)
        if (!experimentalFeatures) {
            assertWithMessage("experimental capabilities offered without the user's opt-in")
                .that(h.capabilities.experimental).isEmpty()
        }
        assertThat(h.profile.cpsPerMicroSvH).isGreaterThan(0.0)
        if (Capability.SPECTRUM in h.capabilities) {
            assertThat(h.capabilities.spectrum!!.channels).isGreaterThan(0)
            assertThat(h.profile.channels).isAnyOf(null, h.capabilities.spectrum!!.channels)
        }
        assertWithMessage("firmwareManager must exist iff FIRMWARE_UPDATE is advertised")
            .that(r.connection.firmwareManager != null).isEqualTo(Capability.FIRMWARE_UPDATE in h.capabilities)
        assertThat(r.connection.identity).isEqualTo(h.identity)
    }

    @Test
    fun commandsBeforeHandshakeFailCleanly() = conformanceTest {
        val r = rig()
        val e = runCatching { r.connection.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorStateException::class.java)
        r.connection.handshake() // the connection is still usable
    }

    // ---- data stream -----------------------------------------------------------------------------

    @Test
    fun readingsAreMonotonicFiniteAndHonest() = conformanceTest {
        val r = connected()
        val caps = r.connection.capabilities!!
        val c = collect(r.connection)
        advance(streamMs)
        c.job!!.cancel()
        assertWithMessage("stream failed: ${c.failure}").that(c.failure).isNull()
        val readings = c.readings
        val expected = streamMs / caps.nominalReadingIntervalMs
        assertWithMessage("readings in $streamMs ms").that(readings.size.toLong()).isAtLeast(expected / 2)
        readings.zipWithNext().forEach { (a, b) ->
            assertWithMessage("elapsed strictly increasing").that(b.elapsedMs).isGreaterThan(a.elapsedMs)
            assertWithMessage("wall time non-decreasing").that(b.wallMs).isAtLeast(a.wallMs)
        }
        val now = testScheduler.currentTime
        for (e in c.events) {
            assertWithMessage("event in the future: $e").that(e.elapsedMs).isAtMost(now)
            checkHonest(e, caps.supported)
        }
        if (Capability.LIVE_COUNT_RATE in caps) assertThat(readings.all { it.cps != null }).isTrue()
    }

    private fun checkHonest(e: DetectorEvent, caps: Set<Capability>) {
        fun req(present: Boolean, cap: Capability, what: String) {
            if (present) assertWithMessage("$what without $cap: $e").that(cap in caps).isTrue()
        }
        fun finite(v: Double?, what: String, max: Double = Double.MAX_VALUE) {
            if (v == null) return
            assertWithMessage("$what finite in $e").that(v.isFinite()).isTrue()
            assertWithMessage("$what ≥ 0 in $e").that(v).isAtLeast(0.0)
            assertWithMessage("$what ≤ $max in $e").that(v).isAtMost(max)
        }
        when (e) {
            is DetectorEvent.Reading -> {
                req(e.cps != null, Capability.LIVE_COUNT_RATE, "cps")
                req(e.doseRateMicroSvH != null, Capability.DOSE_RATE, "dose rate")
                req(e.cpsErrPct != null || e.doseRateErrPct != null, Capability.DEVICE_UNCERTAINTY, "device uncertainty")
                req(e.counts != null, Capability.INTERVAL_COUNTS, "interval counts")
                req(e.position != null, Capability.DEVICE_POSITION, "device position")
                finite(e.cps, "cps", 1e7)
                finite(e.doseRateMicroSvH, "dose rate", 1e7)
                finite(e.cpsErrPct, "cps error %", 1000.0)
                finite(e.doseRateErrPct, "dose-rate error %", 1000.0)
                if (e.counts != null) assertThat(e.intervalMs).isNotNull()
            }
            is DetectorEvent.Pulses -> req(true, Capability.PULSE_EVENTS, "pulses")
            is DetectorEvent.Status -> {
                req(e.batteryPct != null, Capability.BATTERY, "battery")
                req(e.charging != null, Capability.CHARGING_STATE, "charging")
                req(e.temperatureC != null, Capability.TEMPERATURE, "temperature")
                req(e.accumulatedDoseMicroSv != null, Capability.ACCUMULATED_DOSE, "accumulated dose")
                e.batteryPct?.let { assertThat(it).isIn(0..100) }
                // 125 °C: the TMP102 (ScintiCore) and similar consumer sensors top out there.
                e.temperatureC?.let { assertThat(it).isIn(com.google.common.collect.Range.closed(-60.0, 125.0)) }
                finite(e.accumulatedDoseMicroSv, "accumulated dose")
            }
            is DetectorEvent.DeviceAlarm -> req(true, Capability.DEVICE_ALARM_EVENTS, "device alarm")
            is DetectorEvent.PoweredOffByUser -> req(true, Capability.POWER_OFF, "powered off by user")
            is DetectorEvent.DeviceNotice, is DetectorEvent.LinkDiagnostic -> Unit
        }
    }

    @Test
    fun unitsAreSane() = conformanceTest {
        val r = connected()
        val trueCps = r.device.trueCps
        assumeTrue("simulator reports no true count rate", trueCps != null)
        val c = collect(r.connection)
        advance(streamMs + 30_000)
        c.job!!.cancel()
        val late = c.readings.drop(c.readings.size / 2)
        val cps = late.mapNotNull { it.cps }
        assumeTrue(cps.isNotEmpty())
        val median = Series.upperMedian(cps.toDoubleArray())
        assertWithMessage("median cps vs true $trueCps").that(median).isWithin(trueCps!! * cpsTolerance).of(trueCps)
        val profile = r.connection.profile!!
        val dose = late.mapNotNull { it.doseRateMicroSvH }
        if (dose.isNotEmpty()) {
            val expected = median / profile.cpsPerMicroSvH
            val m = Series.upperMedian(dose.toDoubleArray())
            assertWithMessage("dose rate µSv/h vs cps/sensitivity").that(m).isIn(com.google.common.collect.Range.closed(expected / 2, expected * 2))
        }
    }

    // ---- capability honesty -----------------------------------------------------------------------

    @Test
    fun unadvertisedCommandsFailCleanlyAndAdvertisedOnesWork() = conformanceTest {
        val r = connected()
        val caps = r.connection.capabilities!!
        val c = collect(r.connection)
        advance(2_000)
        for (cmd in DetectorCommand.samples()) {
            val result = runCatching { r.connection.execute(cmd) }
            if (caps.supports(cmd)) {
                assertWithMessage("${cmd.name} is advertised but failed: ${result.exceptionOrNull()}").that(result.isSuccess).isTrue()
            } else {
                assertWithMessage("${cmd.name} is not advertised").that(result.exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)
            }
            advance(300)
        }
        val before = c.readings.size
        // Slow polling devices (uRADMonitor, for example) may not produce another reading in
        // the old fixed five-second window. Give them one full advertised interval plus margin.
        advance(maxOf(5_000L, caps.nominalReadingIntervalMs + 1_000L))
        c.job!!.cancel()
        assertWithMessage("stream failed: ${c.failure}").that(c.failure).isNull()
        assertWithMessage("readings continue after commands").that(c.readings.size).isGreaterThan(before)
    }

    @Test
    fun destructiveCommandsNeedConfirmationAndSendNothingWithout() = conformanceTest {
        val r = connected()
        val caps = r.connection.capabilities!!
        val gattLoop = r.device.transport as? LoopbackGattTransport
        val streamLoop = r.device.transport as? LoopbackStreamTransport
        fun writeCount(): Int? = gattLoop?.writes?.size ?: streamLoop?.writes?.size
        for (cmd in DetectorCommand.destructiveSamples()) {
            val writesBefore = writeCount()
            val e = runCatching { r.connection.execute(cmd) }.exceptionOrNull()
            if (caps.supports(cmd)) {
                assertWithMessage("${cmd.name} unconfirmed").that(e).isInstanceOf(ConfirmationRequiredException::class.java)
            } else {
                assertWithMessage("${cmd.name} is not advertised").that(e).isInstanceOf(UnsupportedCapabilityException::class.java)
            }
            if (writesBefore != null) assertWithMessage("${cmd.name} must not touch the link").that(writeCount()).isEqualTo(writesBefore)
        }
    }

    @Test
    fun powerOffEndsTheStreamNormally() = conformanceTest {
        val r = connected()
        assumeTrue(Capability.POWER_OFF in r.connection.capabilities!!)
        val c = collect(r.connection)
        advance(2_000)
        val result = runCatching { r.connection.execute(DetectorCommand.PowerOff(confirm = true)) }
        assertWithMessage("power off: ${result.exceptionOrNull()}").that(result.isSuccess).isTrue()
        advance(5_000)
        assertWithMessage("stream must complete normally, not fail: ${c.failure}").that(c.failure).isNull()
        assertWithMessage("stream completed").that(c.job!!.isCompleted).isTrue()
        assertThat(c.events.last()).isInstanceOf(DetectorEvent.PoweredOffByUser::class.java)
        assertThat(c.events.count { it is DetectorEvent.PoweredOffByUser }).isEqualTo(1)
        assertThat(runCatching { r.connection.execute(DetectorCommand.ReadFirmwareInfo) }.exceptionOrNull())
            .isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun settingsBackupRoundTripsWhenAdvertised() = conformanceTest {
        val r = connected()
        assumeTrue(Capability.SETTINGS_BACKUP in r.connection.capabilities!!)
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, settings.toValues())
        val back = DeviceSettingsSnapshot.fromJson(snap.toJson())
        assertThat(back.values).isEqualTo(snap.values)
        val report = r.connection.execute(DetectorCommand.RestoreSettings(back))
        assertWithMessage("restoring the current settings changes nothing: ${report.results}").that(report.written).isEqualTo(0)
        assertThat(report.ok).isTrue()
    }

    @Test
    fun diagnosticsAreCompleteWhenAdvertised() = conformanceTest {
        val r = connected()
        val caps = r.connection.capabilities!!
        assumeTrue(Capability.DIAGNOSTICS in caps)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        assertThat(d.identity).isEqualTo(r.connection.identity)
        assertThat(d.section(DiagnosticSectionId.IDENTITY)?.entries.orEmpty()).isNotEmpty()
        if (Capability.FIRMWARE_INFO in caps) assertThat(d.firmware?.components.orEmpty()).isNotEmpty()
        if (Capability.REGISTER_BROWSER in caps) assertThat(r.connection.execute(DetectorCommand.ReadRegisters).rows).isNotEmpty()
        val snap = r.connection.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(snap.identity).isEqualTo(r.connection.identity)
        assertThat(snap.diff(snap)).isEmpty()
    }

    // ---- failure behaviour ------------------------------------------------------------------------

    @Test
    fun linkLossEndsTheStreamAndFailsCommandsFast() = conformanceTest {
        val r = connected()
        val c = collect(r.connection)
        advance(3_000)
        r.device.dropLink()
        advance(3_000)
        assertWithMessage("stream must end with DetectorLinkLostException").that(c.failure).isInstanceOf(DetectorLinkLostException::class.java)
        val e = runCatching { r.connection.execute(DetectorCommand.ReadFirmwareInfo) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorException::class.java)
        if (r.connection.capabilities!!.supports(DetectorCommand.ReadFirmwareInfo)) assertThat(e).isInstanceOf(DetectorLinkLostException::class.java)
        r.connection.close()
        r.connection.close() // idempotent
    }

    @Test
    fun abortFromTheTransportOwnerFailsFast() = conformanceTest {
        val r = connected()
        val c = collect(r.connection)
        advance(1_000)
        r.connection.abort("test abort")
        advance(2_000)
        assertThat(c.failure).isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun garbageNotificationsDoNotCrash() = conformanceTest {
        val r = connected()
        val c = collect(r.connection)
        advance(2_000)
        val rnd = Random(1234)
        repeat(40) {
            r.device.injectGarbage(rnd.nextBytes(rnd.nextInt(1, 60)))
            advance(rnd.nextLong(10, 400))
        }
        val mark = c.readings.size
        advance(30_000)
        c.job!!.cancel()
        val f = c.failure
        if (f != null) {
            assertWithMessage("only DetectorExceptions may escape").that(f).isInstanceOf(DetectorException::class.java)
        } else {
            assertWithMessage("readings resume after garbage").that(c.readings.size).isGreaterThan(mark)
            c.readings.zipWithNext().forEach { (a, b) -> assertThat(b.elapsedMs).isGreaterThan(a.elapsedMs) }
        }
    }

    @Test
    fun truncatedFramesDoNotCrash() = conformanceTest {
        val r = connected()
        val c = collect(r.connection)
        advance(2_000)
        assumeTrue("simulator can't truncate frames", r.device.truncateNextFrame())
        val mark = c.readings.size
        advance(40_000)
        c.job!!.cancel()
        val f = c.failure
        if (f != null) {
            assertWithMessage("only DetectorExceptions may escape").that(f).isInstanceOf(DetectorException::class.java)
        } else {
            assertWithMessage("readings resume after a truncated frame").that(c.readings.size).isGreaterThan(mark)
        }
    }

    @Test
    fun closedConnectionRejectsEverything() = conformanceTest {
        val r = connected()
        r.connection.close()
        assertThat(runCatching { r.connection.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorException::class.java)
    }

    companion object {
        /** 2026-12-23 12:00 UTC. */
        const val WALL_BASE = 1_798_027_200_000L
    }
}
