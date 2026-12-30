package app.fieldtick.detector.testkit

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.bestEffort
import app.fieldtick.detector.diagnostics
import app.fieldtick.detector.firmwareInfo
import app.fieldtick.detector.linkAbortReason
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

/** The shared plumbing of [BaseDetectorConnection]: link events, universal commands, identity section, [bestEffort]. */
class ConnectionPlumbingTest {
    private class Plumbing(val transport: LoopbackStreamTransport) : BaseDetectorConnection("plumb", DriverEnvironment()) {
        val reasons = ArrayList<String>()
        var swallowDisconnect = false

        init { abortOnLinkEvents(transport) { swallowDisconnect } }

        override fun onAbort(reason: String) { reasons += reason }

        override suspend fun doHandshake() = HandshakeResult(
            DetectorIdentity("plumb", "Vend", "Mod", "SN1", listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, "1.0")), storageKey = "plumb:SN1"),
            Capabilities(setOf(Capability.FIRMWARE_INFO, Capability.DIAGNOSTICS), 1000),
            DetectorProfile(10.0),
        )

        override suspend fun readDiagnostics(experimental: Boolean) = DetectorDiagnostics(
            identity = ident,
            sections = listOf(identitySection("Device ID", serialNote = "a note", extras = listOf(DiagnosticEntry("x", "X", "1")))),
            firmware = readFirmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = 0,
        )

        override fun events(): Flow<DetectorEvent> = emptyFlow()

        fun readIdent() = ident
    }

    private fun transport() = LoopbackStreamTransport(
        LinkProfile.BtSpp("SPP"),
        object : SimulatedStreamPeer { override fun attach(link: StreamPeerLink) {} },
    )

    @Test
    fun everyTerminalLinkEventAbortsWithOneWording() {
        val cases = listOf<(LoopbackStreamTransport) -> Unit>(
            { it.drop("r") }, { it.detach("r") }, { it.permissionLost("r") }, { it.blockedWhileLocked("r") },
        )
        val expected = listOf("link lost: r", "detached: r", "permission lost: r", "blocked while locked: r")
        for ((i, fire) in cases.withIndex()) {
            val c = Plumbing(transport())
            fire(c.transport)
            assertThat(c.reasons).containsExactly(expected[i])
        }
        assertThat(linkAbortReason(TransportEvent.MtuChanged(185))).isNull()
    }

    @Test
    fun aDriverCanHandleItsOwnDisconnect() {
        val c = Plumbing(transport())
        c.swallowDisconnect = true
        c.transport.drop("power-off")
        assertThat(c.reasons).isEmpty()
    }

    @Test
    fun universalCommandsAreAnsweredByTheBase() = runTest {
        val c = Plumbing(transport())
        c.handshake()
        assertThat(c.firmwareInfo().components.single().version).isEqualTo("1.0")
        val section = c.diagnostics().sections.single()
        assertThat(section.id).isEqualTo(DiagnosticSectionId.IDENTITY)
        assertThat(section.entries.map { it.key to it.label }).containsExactly(
            DiagnosticKeys.VENDOR to "Vendor", DiagnosticKeys.MODEL to "Model", DiagnosticKeys.SERIAL to "Device ID",
            DiagnosticKeys.DRIVER to "Driver", "x" to "X",
        ).inOrder()
        val serial = section.entries.first { it.key == DiagnosticKeys.SERIAL }
        assertThat(serial.sensitive).isTrue()
        assertThat(serial.note).isEqualTo("a note")
    }

    @Test
    fun identityBeforeTheHandshakeIsAStateError() {
        val c = Plumbing(transport())
        assertThrows(DetectorStateException::class.java) { c.readIdent() }
    }

    @Test
    fun bestEffortSwallowsOrdinaryFailuresOnly() = runTest {
        assertThat(bestEffort<String> { throw IllegalStateException("x") }).isNull()
        assertThat(bestEffort { "v" }).isEqualTo("v")
        assertThrows(DetectorLinkLostException::class.java) { runBlockingBestEffort(DetectorLinkLostException("gone")) }
        assertThrows(CancellationException::class.java) { runBlockingBestEffort(CancellationException("cancelled")) }
        assertThrows(OutOfMemoryError::class.java) { runBlockingBestEffort(OutOfMemoryError()) }
    }

    private fun runBlockingBestEffort(t: Throwable) = kotlinx.coroutines.runBlocking { bestEffort<String> { throw t } }
}
