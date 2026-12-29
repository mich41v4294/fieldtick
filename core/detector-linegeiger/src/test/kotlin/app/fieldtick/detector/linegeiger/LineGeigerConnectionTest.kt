package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.diagnostics
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Test

class LineGeigerConnectionTest {

    private class Rig(
        scope: TestScope,
        config: LineGeigerConfig = LineGeigerConfig(preset = LineGeigerPreset.MIGHTY_OHM),
        configId: String? = null,
        name: String? = null,
        address: String? = "usb dev/1",
        peerName: String? = null,
    ) {
        var next = "CPS, 5, CPM, 300, uSv/hr, 1.71, FAST"
        val peer = FakeLineGeigerStreamPeer(scope.backgroundScope, { next }, autoStream = false)
        val transport = LoopbackStreamTransport(
            LinkProfile.UsbSerial("USB Serial", emptyList(), 9_600), peer, peerAddress = address, peerName = peerName,
        )
        val conn = LineGeigerDriver(config, configId, name).create(
            transport,
            DriverEnvironment(object : DetectorClock {
                override fun elapsedMs() = scope.testScheduler.currentTime
                override fun wallMs() = 1_798_027_200_000L + scope.testScheduler.currentTime
            }),
        )
        val events = mutableListOf<DetectorEvent>()
        var failure: Throwable? = null

        fun collect(scope: TestScope) {
            scope.backgroundScope.launch {
                try { conn.events().collect { events += it } } catch (e: Throwable) { failure = e }
            }
        }
    }

    @Test
    fun invalidConfigFailsTheHandshake() = runTest {
        val rig = Rig(this, LineGeigerConfig(baudRate = 0))
        val e = runCatching { rig.conn.handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorStateException::class.java)
        assertThat(e).hasMessageThat().contains("Baud rate")
    }

    @Test
    fun identityFallsBackFromPeerToConfigToPreset() = runTest {
        val sanitised = Rig(this, address = "usb dev/1", peerName = "Peer name").conn.handshake().identity
        assertThat(sanitised.serial).isEqualTo("usb_dev_1")
        assertThat(sanitised.model).isEqualTo("Peer name")

        val byConfig = Rig(this, configId = "my cfg", name = " ", address = " ").conn.handshake().identity
        assertThat(byConfig.serial).isEqualTo("my_cfg")
        assertThat(byConfig.model).isEqualTo(LineGeigerPreset.MIGHTY_OHM.displayName)

        val byPreset = Rig(this, address = null, name = "Mine").conn.handshake().identity
        assertThat(byPreset.serial).isEqualTo("mightyohm")
        assertThat(byPreset.model).isEqualTo("Mine")
    }

    @Test
    fun capabilitiesFollowThePresetAndRegex() = runTest {
        val mighty = Rig(this).conn.handshake().capabilities
        assertThat(Capability.DOSE_RATE in mighty).isTrue()
        assertThat(Capability.INTERVAL_COUNTS in mighty).isFalse()
        val bare = Rig(this, LineGeigerConfig(preset = LineGeigerPreset.BARE_CPM)).conn.handshake().capabilities
        assertThat(Capability.DOSE_RATE in bare).isFalse()
        assertThat(Capability.LIVE_COUNT_RATE in bare).isTrue()
    }

    @Test
    fun badLinesBecomeDiagnosticsAndTheStreamContinues() = runTest {
        val rig = Rig(this)
        rig.conn.handshake()
        rig.collect(this)
        runCurrent()
        rig.next = "garbage"; rig.peer.sendOne()
        rig.next = "  "; rig.peer.sendOne()
        rig.next = "CPS, 5, CPM, 300, uSv/hr, 1.71"; rig.peer.sendOne()
        runCurrent()

        val diag = rig.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()
        assertThat(diag.map { it.kind }).containsExactly(LinkDiagnosticKind.FRAME_DISCARDED, LinkDiagnosticKind.INFO).inOrder()
        val reading = rig.events.filterIsInstance<DetectorEvent.Reading>().single()
        assertThat(reading.cps).isEqualTo(5.0)
        assertThat(reading.doseRateMicroSvH).isWithin(1e-9).of(1.71)
        assertThat(reading.counts).isNull()
        assertThat(rig.failure).isNull()
    }

    @Test
    fun overlongLineWithoutDelimiterIsDiscardedNotBuffered() = runTest {
        val rig = Rig(this)
        rig.conn.handshake()
        rig.collect(this)
        runCurrent()
        rig.transport.injectGarbage(ByteArray(LineGeigerDriver.MAX_LINE_BYTES + 200) { 'x'.code.toByte() } + '\n'.code.toByte())
        rig.next = "CPS, 1, CPM, 60, uSv/hr, 0.1"; rig.peer.sendOne()
        runCurrent()
        assertThat(rig.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
        assertThat(rig.events.filterIsInstance<DetectorEvent.Reading>()).hasSize(1)
    }

    @Test
    fun doseRateOnlyLinesStillYieldACountRate() = runTest {
        val rig = Rig(this, LineGeigerConfig(preset = LineGeigerPreset.CURIE_BT, tube = GeigerTube.CUSTOM, customCpmPerMicroSvH = 60.0))
        rig.conn.handshake()
        rig.collect(this)
        runCurrent()
        rig.next = "RATE=2.0"; rig.peer.sendOne()
        runCurrent()
        // 2 uSv/h x (60 cpm per uSv/h) / 60 = 2 cps.
        assertThat(rig.events.filterIsInstance<DetectorEvent.Reading>().single().cps).isWithin(1e-9).of(2.0)
    }

    @Test
    fun linkLossEndsTheEventStreamWithLinkLost() = runTest {
        val rig = Rig(this)
        rig.conn.handshake()
        rig.collect(this)
        runCurrent()
        rig.transport.drop("cable pulled")
        runCurrent()
        assertThat(rig.failure).isInstanceOf(DetectorLinkLostException::class.java)
        assertThat(rig.failure).hasMessageThat().contains("cable pulled")
    }

    @Test
    fun diagnosticsCountLinesAndMarkTheSerialSensitive() = runTest {
        val rig = Rig(this)
        rig.conn.handshake()
        rig.collect(this)
        runCurrent()
        rig.next = "CPS, 5, CPM, 300, uSv/hr, 1.71"; rig.peer.sendOne()
        rig.next = "nope"; rig.peer.sendOne()
        runCurrent()
        val d = rig.conn.diagnostics()
        val link = d.section(DiagnosticSectionId.LINK)!!.entries.associate { it.key to it.value }
        assertThat(link["link.accepted"]).isEqualTo("1")
        assertThat(link["link.rejected"]).isEqualTo("1")
        assertThat(d.section(DiagnosticSectionId.IDENTITY)!!.entries.single { it.label == "Serial" }.sensitive).isTrue()
        assertThat(d.section(DiagnosticSectionId.LIVE)!!.entries.map { it.key }).contains("live.usvh")
    }
}
