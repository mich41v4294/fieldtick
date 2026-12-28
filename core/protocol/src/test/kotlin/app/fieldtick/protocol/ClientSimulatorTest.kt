package app.fieldtick.protocol

import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

class ClientSimulatorTest {
    private var now = 1_000_000L

    private fun sim(cps: Double = 22.0) = SimulatedRadiacode(Scenarios.constant(cps), { now }, Random(42))

    @Test
    fun handshakeIdentifiesDeviceAndLoadsDeclaredLayouts() = runTest {
        val client = RadiacodeClient(sim())
        val id = client.handshake()
        assertThat(id.serial).isEqualTo(SimulatedRadiacode.SERIAL)
        assertThat(id.model).isEqualTo("RC-110")
        assertThat(id.firmware.display).isEqualTo("4.15")
        assertThat(client.configSource).isEqualTo("device")
        assertThat(client.config!!.specFormatVersion).isEqualTo(1)
    }

    /** Drops the link right before the [dropAtWrite]-th request (1-based), like a Bluetooth disconnect mid-handshake. */
    private class DroppingTransport(
        private val inner: SimulatedRadiacode,
        private val dropAtWrite: Int,
    ) : RadiacodeTransport {
        lateinit var client: RadiacodeClient
        private var writes = 0
        override suspend fun write(chunk: ByteArray) {
            if (++writes == dropAtWrite) {
                client.abort("link lost")
                return
            }
            inner.write(chunk)
        }
        override fun setNotificationHandler(handler: (ByteArray) -> Unit) = inner.setNotificationHandler(handler)
    }

    @Test
    fun aLinkLostDuringTheBacklogDrainFailsTheHandshake() = runTest {
        // writes: exchange, time, vsfr, version, serial, configuration, backlog (7th)
        val t = DroppingTransport(sim(), dropAtWrite = 7)
        t.client = RadiacodeClient(t)
        val failure = runCatching { t.client.handshake() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(LinkLostException::class.java)
    }

    @Test
    fun aLinkLostDuringTheConfigurationReadFailsTheHandshake() = runTest {
        val t = DroppingTransport(sim(), dropAtWrite = 6)
        t.client = RadiacodeClient(t)
        val failure = runCatching { t.client.handshake() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(LinkLostException::class.java)
    }

    @Test
    fun dataBufDeliversRealTimeRecordsMatchingTheField() = runTest {
        val client = RadiacodeClient(sim(cps = 200.0))
        client.handshake()
        now += 30_000
        val r = client.readDataBuf()
        assertThat(r.stopReason).isEqualTo(DataBufResult.COMPLETE)
        val rt = r.records.filterIsInstance<DataRecord.RealTime>()
        assertThat(rt).hasSize(60)
        assertThat(rt.last().countRate).isWithin(40.0).of(200.0)
        assertThat(Units.doseRateToMicroSvH(rt.last().doseRate)).isWithin(0.6).of(200.0 / 77)
        assertThat(r.records.filterIsInstance<DataRecord.Rare>()).isNotEmpty()
        // the 1 µSv/h default alarm triggers a dose-rate event with a payload
        val ev = r.records.filterIsInstance<DataRecord.Event>().single()
        assertThat(ev.kind).isEqualTo(DeviceEventCode.DOSE_RATE_ALARM1)
        // next read only returns new records
        now += 1_000
        assertThat(client.readDataBuf().records.filterIsInstance<DataRecord.RealTime>()).hasSize(2)
    }

    @Test
    fun spectrumIsCompleteAndResettable() = runTest {
        val client = RadiacodeClient(sim(cps = 500.0))
        client.handshake()
        now += 60_000
        client.readDataBuf()
        val s = client.readSpectrum()
        assertThat(s.counts).hasLength(1024)
        assertThat(s.totalCounts).isGreaterThan(20_000L)
        assertThat(s.durationS).isEqualTo(60)
        client.resetSpectrum()
        assertThat(client.readSpectrum().totalCounts).isEqualTo(0L)
    }

    @Test
    fun registersAndLocatorSignal() = runTest {
        val s = sim()
        val client = RadiacodeClient(s)
        client.handshake()
        client.setSoundEvents(CtrlBits.ALARMS_ONLY)
        client.setVibrationEvents(CtrlBits.ALARMS_ONLY or CtrlBits.CLICKS)
        client.playLocatorSignal()
        assertThat(client.readVsfr(Vsfr.SOUND_CTRL)).isEqualTo(CtrlBits.ALARMS_ONLY.toLong())
        assertThat(s.registers[Vsfr.VIBRO_CTRL]!! and CtrlBits.CLICKS).isEqualTo(0)
        assertThat(s.locatorBeeps).isEqualTo(1)
    }

    @Test
    fun lostNotificationsTimeOutAndTheClientRecovers() = runTest {
        val s = sim(cps = 500.0)
        val client = RadiacodeClient(s)
        client.handshake()
        now += 60_000
        client.readDataBuf()
        s.dropEveryNthNotification = 7
        val failure = runCatching { client.readSpectrum() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(ProtocolException::class.java)
        s.dropEveryNthNotification = 0
        now += 1_000
        assertThat(client.readDataBuf().complete).isTrue()
    }

    @Test
    fun lateFrameFromAnEarlierRequestIsIgnored() = runTest {
        val inner = sim()
        var injectStale = false
        val transport = object : RadiacodeTransport {
            private var h: (ByteArray) -> Unit = {}
            override suspend fun write(chunk: ByteArray) {
                if (injectStale) {
                    injectStale = false
                    // A complete reply for a different sequence number arrives first.
                    val body = ByteWriter().u16(Cmd.RD_VIRT_STRING).u8(0).u8(0x9F).i32(1).i32(0).toByteArray()
                    h(ByteWriter().i32(body.size).bytes(body).toByteArray())
                }
                inner.write(chunk)
            }
            override fun setNotificationHandler(handler: (ByteArray) -> Unit) { h = handler; inner.setNotificationHandler(handler) }
        }
        val client = RadiacodeClient(transport)
        client.handshake()
        injectStale = true
        now += 2_000
        val r = client.readDataBuf()
        assertThat(r.records.filterIsInstance<DataRecord.RealTime>()).hasSize(4)
    }

    @Test
    fun stalledFrameTailArrivingLateDoesNotCorruptTheNextCommand() = runTest {
        val s = sim(cps = 300.0)
        val client = RadiacodeClient(s)
        client.handshake()
        now += 60_000
        s.holdTailAfter = 3 // the DATA_BUF reply stops after 3 notifications…
        assertThat(runCatching { client.readDataBuf() }.exceptionOrNull()).isInstanceOf(ResponseTimeoutException::class.java)
        now += 1_000        // …and the rest shows up during the next request
        val r = client.readDataBuf()
        assertThat(r.complete).isTrue()
        assertThat(r.records.filterIsInstance<DataRecord.RealTime>()).hasSize(2)
        assertThat(client.readSpectrum().counts).hasLength(1024)
    }

    @Test
    fun abortFailsFastWithLinkLost() = runTest {
        val client = RadiacodeClient(sim())
        client.handshake()
        client.abort("GATT disconnected")
        assertThat(runCatching { client.readDataBuf() }.exceptionOrNull()).isInstanceOf(LinkLostException::class.java)
    }

    @Test
    fun configurationFailureFallsBackToBundledLayouts() = runTest {
        val s = sim(cps = 100.0).apply { serveConfiguration = false }
        val client = RadiacodeClient(s)
        client.handshake()
        assertThat(client.configSource).isEqualTo("bundled-4.15")
        now += 20_000
        val r = client.readDataBuf()
        assertThat(r.complete).isTrue()
        assertThat(r.records.filterIsInstance<DataRecord.DoseCounter>()).isNotEmpty()

        val old = sim().apply { serveConfiguration = false; firmwareMinor = 14 }
        val c414 = RadiacodeClient(old)
        c414.handshake()
        assertThat(c414.configSource).isEqualTo("bundled-4.14")
    }

    @Test
    fun handshakeDiscardsTheBacklog() = runTest {
        val s = sim(cps = 300.0)
        val first = RadiacodeClient(s)
        first.handshake()
        now += 60_000 // records pile up while "disconnected"
        val second = RadiacodeClient(s)
        second.handshake()
        now += 500
        assertThat(second.readDataBuf().records.filterIsInstance<DataRecord.RealTime>()).hasSize(1)
    }

    /** Loses the next request (like a reply that never comes back), then behaves. */
    private class LosingTransport(private val inner: SimulatedRadiacode) : RadiacodeTransport {
        var loseNext = false
        override suspend fun write(chunk: ByteArray) {
            if (loseNext) { loseNext = false; return }
            inner.write(chunk)
        }
        override fun setNotificationHandler(handler: (ByteArray) -> Unit) = inner.setNotificationHandler(handler)
    }

    @Test
    fun aLostLivePollFailsFastInsteadOfFreezingTheReadingForTheCommandTimeout() = runTest {
        val t = LosingTransport(sim())
        val client = RadiacodeClient(t)
        client.handshake()
        t.loseNext = true
        val started = testScheduler.currentTime
        val failure = runCatching { client.readDataBufRaw() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(ResponseTimeoutException::class.java)
        val took = testScheduler.currentTime - started
        // (The client measures its own elapsed time on the real clock, so allow for a few real milliseconds.)
        assertThat(took).isIn(com.google.common.collect.Range.closed(RadiacodeClient.POLL_FIRST_BYTE_TIMEOUT_MS - 200, RadiacodeClient.POLL_FIRST_BYTE_TIMEOUT_MS))
        // Well inside the 5 s no-data warning, with the next poll's quiet period included.
        assertThat(took + RadiacodeClient.QUIET_MAX_MS).isLessThan(RadiacodeClient.FIRST_BYTE_TIMEOUT_MS)
        now += 1_000
        assertThat(client.readDataBuf().records.filterIsInstance<DataRecord.RealTime>()).isNotEmpty()
    }

    @Test
    fun otherCommandsKeepTheLongReplyTimeout() = runTest {
        val t = LosingTransport(sim())
        val client = RadiacodeClient(t)
        client.handshake()
        t.loseNext = true
        val started = testScheduler.currentTime
        assertThat(runCatching { client.readVsfr(Vsfr.DEVICE_TIME) }.exceptionOrNull()).isInstanceOf(ResponseTimeoutException::class.java)
        assertThat(testScheduler.currentTime - started).isAtLeast(RadiacodeClient.FIRST_BYTE_TIMEOUT_MS - 200)
    }
}
