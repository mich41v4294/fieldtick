package app.fieldtick.capture

import app.fieldtick.codec.toHex
import app.fieldtick.detector.FrameDirection
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class CaptureStepKind { ADVERTISEMENT, CONNECT, SERVICES, DEVICE_INFO, SUBSCRIBE, USB_DESCRIPTORS, LAN_PROBE, LISTEN }
enum class StepStatus { PENDING, RUNNING, DONE, SKIPPED, FAILED }

data class CaptureStep(val kind: CaptureStepKind, val status: StepStatus = StepStatus.PENDING, val detail: String? = null)

/** Live state of a capture, for the progress screen. [data] is set when [finished]. */
data class CaptureProgress(
    val steps: List<CaptureStep>,
    val elapsedMs: Long = 0,
    val listenMs: Long = 0,
    val frames: Int = 0,
    val bytes: Int = 0,
    val markers: Int = 0,
    val finished: Boolean = false,
    val outcome: CaptureOutcome? = null,
    val data: CaptureData? = null,
) {
    fun step(kind: CaptureStepKind): CaptureStep? = steps.firstOrNull { it.kind == kind }
}

/**
 * One read-only capture of one detector. Start it with [start]; it walks the steps for the source's transport
 * (advertisement, connect, services, device information, subscribe, listen), records into [recorder], and
 * finishes with [CaptureData]. A failed connect still yields a partial capture (the advertisement alone is
 * already useful). [finish] ends the listening early (the "Skip" button), [cancel] aborts everything.
 *
 * Nothing here can write: the ports have no such method, and [FrameDirection.OUT] is never recorded.
 */
class DetectorCaptureSession(
    private val scope: CoroutineScope,
    private val source: CaptureSource,
    val recorder: DetectorCaptureRecorder,
    private val listenMs: Long = 30_000,
    private val connectTimeoutMs: Long = 25_000,
    private val tickMs: Long = 250,
) {
    private val _progress = MutableStateFlow(CaptureProgress(initialSteps(source)))
    val progress: StateFlow<CaptureProgress> = _progress
    private val result = CompletableDeferred<CaptureData>()
    private var job: Job? = null
    @Volatile private var finishRequested = false

    /** Completes with the capture (also when cancelled or partial). */
    suspend fun await(): CaptureData = result.await()

    fun start(): DetectorCaptureSession {
        if (job != null) return this
        recorder.start()
        job = scope.launch {
            var outcome = CaptureOutcome.COMPLETE
            try {
                outcome = run()
            } catch (e: CancellationException) {
                outcome = CaptureOutcome.CANCELLED
            } catch (e: Throwable) {
                recorder.addError("capture failed: ${e.message ?: e::class.simpleName}")
                outcome = CaptureOutcome.PARTIAL
            } finally {
                val data = recorder.snapshot(outcome)
                _progress.update { it.copy(finished = true, outcome = outcome, data = data, elapsedMs = data.durationMs, frames = data.frames.size, bytes = recorder.byteCount) }
                result.complete(data)
            }
        }
        return this
    }

    /** Stop listening now and finish with what was captured. */
    fun finish() { finishRequested = true }

    /** Abort. [await] completes with whatever was gathered so far, outcome CANCELLED. */
    fun cancel() { job?.cancel() }

    fun addMarker(kind: String, note: String = ""): CaptureMarker? =
        recorder.addMarker(kind, note).also { publish() }

    // ---- steps --------------------------------------------------------------------------------

    private suspend fun run(): CaptureOutcome = when (val s = source) {
        is CaptureSource.Ble -> runBle(s)
        is CaptureSource.Classic -> runStream(s.port, CaptureStepKind.CONNECT) { s.port.listen(it) }
        is CaptureSource.Usb -> runUsb(s)
        is CaptureSource.Lan -> runLan(s)
        is CaptureSource.Facts -> runFacts(s)
    }

    private suspend fun runFacts(s: CaptureSource.Facts): CaptureOutcome {
        s.advertisement?.let { recorder.recordAdvertisement(it) }
        mark(CaptureStepKind.ADVERTISEMENT, if (s.advertisement != null) StepStatus.DONE else StepStatus.SKIPPED)
        skipRemaining()
        return CaptureOutcome.PARTIAL
    }

    private suspend fun runBle(s: CaptureSource.Ble): CaptureOutcome {
        s.advertisement?.let { recorder.recordAdvertisement(it) }
        mark(CaptureStepKind.ADVERTISEMENT, if (s.advertisement != null) StepStatus.DONE else StepStatus.SKIPPED)

        mark(CaptureStepKind.CONNECT, StepStatus.RUNNING)
        val port = s.port
        val mtu = try {
            val r = withTimeoutOrNull(connectTimeoutMs) {
                port.connect { channel, bytes -> recorder.recordFrame(FrameDirection.IN, channel, bytes); publishThrottled() }
            }
            r ?: throw IllegalStateException("connect timed out")
        } catch (e: CancellationException) {
            runCatchingCancellable { port.close() }
            throw e
        } catch (e: Throwable) {
            recorder.addError("could not connect: ${e.message ?: "unknown error"}")
            mark(CaptureStepKind.CONNECT, StepStatus.FAILED, e.message)
            skipRemaining()
            runCatchingCancellable { port.close() }
            return CaptureOutcome.PARTIAL
        }
        mark(CaptureStepKind.CONNECT, StepStatus.DONE, "MTU $mtu")
        try {
            mark(CaptureStepKind.SERVICES, StepStatus.RUNNING)
            val services = port.discover()
            recorder.setGatt(GattCapture(mtu, services))
            mark(CaptureStepKind.SERVICES, StepStatus.DONE, "${services.size}")

            mark(CaptureStepKind.DEVICE_INFO, StepStatus.RUNNING)
            recorder.setGatt(GattCapture(mtu, readDeviceInformation(port, services)))
            mark(CaptureStepKind.DEVICE_INFO, StepStatus.DONE)

            mark(CaptureStepKind.SUBSCRIBE, StepStatus.RUNNING)
            val subscribed = subscribeAll(port, services)
            mark(CaptureStepKind.SUBSCRIBE, if (subscribed > 0) StepStatus.DONE else StepStatus.SKIPPED, "$subscribed")
            listen()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            recorder.addError("capture stopped: ${e.message ?: "unknown error"}")
            return CaptureOutcome.PARTIAL
        } finally {
            withContextNoCancel { runCatchingCancellable { port.close() } }
        }
        return CaptureOutcome.COMPLETE
    }

    private suspend fun readDeviceInformation(port: ReadOnlyGattPort, services: List<GattServiceInfo>): List<GattServiceInfo> {
        val updated = ArrayList<GattServiceInfo>()
        for (service in services) {
            val chars = ArrayList<GattCharacteristicInfo>()
            for (c in service.characteristics) {
                if ("read" !in c.properties || !shouldRead(service.uuid, c.uuid)) {
                    chars += c
                    continue
                }
                try {
                    val value = withTimeoutOrNull(5_000) { port.read(service.uuid, c.uuid) }
                    if (value == null) {
                        chars += c.copy(readError = "timeout")
                    } else {
                        chars += c.copy(valueHex = value.toHex())
                        recorder.recordDeviceInfo(deviceInfoEntry(service.uuid, c.uuid, value))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    chars += c.copy(readError = e.message?.take(80) ?: "read failed")
                }
            }
            updated += service.copy(characteristics = chars)
        }
        return updated
    }

    private suspend fun subscribeAll(port: ReadOnlyGattPort, services: List<GattServiceInfo>): Int {
        var n = 0
        for (service in services) for (c in service.characteristics) {
            val notify = "notify" in c.properties
            val indicate = "indicate" in c.properties
            if (!notify && !indicate) continue
            try {
                port.subscribe(service.uuid, c.uuid, indicate = !notify && indicate)
                n++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                recorder.addError("could not subscribe to ${CandidateMapper.shortUuid(c.uuid)}: ${e.message?.take(80) ?: "failed"}")
            }
        }
        return n
    }

    private suspend fun runUsb(s: CaptureSource.Usb): CaptureOutcome {
        mark(CaptureStepKind.USB_DESCRIPTORS, StepStatus.RUNNING)
        try {
            val usb = s.port.describe()
            recorder.setUsb(usb)
            usb.manufacturer?.let { recorder.recordDeviceInfo(DeviceInfoEntry("usb", "Manufacturer", text = it)) }
            usb.product?.let { recorder.recordDeviceInfo(DeviceInfoEntry("usb", "Product", text = it)) }
            usb.serial?.let { recorder.recordDeviceInfo(DeviceInfoEntry("usb", "Serial number", text = it)) }
            mark(CaptureStepKind.USB_DESCRIPTORS, StepStatus.DONE, "%04X:%04X".format(usb.vendorId, usb.productId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            recorder.addError("could not read USB descriptors: ${e.message ?: "unknown error"}")
            mark(CaptureStepKind.USB_DESCRIPTORS, StepStatus.FAILED, e.message)
            skipRemaining()
            return CaptureOutcome.PARTIAL
        }
        mark(CaptureStepKind.CONNECT, StepStatus.SKIPPED)
        return try {
            val outcome = listenStream { s.port.listen(it) }
            outcome
        } finally {
            withContextNoCancel { runCatchingCancellable { s.port.close() } }
        }
    }

    private suspend fun runStream(port: ReadOnlySerialPort, kind: CaptureStepKind, start: suspend (RawDataListener) -> Unit): CaptureOutcome {
        mark(CaptureStepKind.ADVERTISEMENT, StepStatus.SKIPPED)
        mark(kind, StepStatus.RUNNING)
        return try {
            listenStream(onConnected = { mark(kind, StepStatus.DONE) }, block = start)
        } finally {
            withContextNoCancel { runCatchingCancellable { port.close() } }
        }
    }

    private suspend fun runLan(s: CaptureSource.Lan): CaptureOutcome {
        mark(CaptureStepKind.LAN_PROBE, StepStatus.RUNNING)
        return try {
            val lan = s.port.probe()
            recorder.setLan(lan)
            mark(CaptureStepKind.LAN_PROBE, StepStatus.DONE, "${lan.probes.size}")
            skipRemaining()
            if (lan.probes.all { it.error != null }) CaptureOutcome.PARTIAL else CaptureOutcome.COMPLETE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            recorder.addError("network probe failed: ${e.message ?: "unknown error"}")
            mark(CaptureStepKind.LAN_PROBE, StepStatus.FAILED, e.message)
            skipRemaining()
            CaptureOutcome.PARTIAL
        }
    }

    /** Runs a blocking-ish listener for the listen window, in a child coroutine we can cancel. */
    private suspend fun listenStream(onConnected: () -> Unit = {}, block: suspend (RawDataListener) -> Unit): CaptureOutcome {
        var failed: Throwable? = null
        val reader = scope.launch {
            try {
                onConnected()
                block { channel, bytes ->
                    recorder.recordFrame(FrameDirection.IN, channel, bytes)
                    publishThrottled()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = e
            }
        }
        try {
            listen { reader.isActive.not() }
        } finally {
            reader.cancel()
        }
        failed?.let { recorder.addError("listening stopped: ${it.message ?: "unknown error"}") }
        return if (failed != null && recorder.frameCount == 0) CaptureOutcome.PARTIAL else CaptureOutcome.COMPLETE
    }

    private suspend fun listen(readerEnded: () -> Boolean = { false }) {
        mark(CaptureStepKind.LISTEN, StepStatus.RUNNING)
        val start = recorder.elapsedMs()
        while (!finishRequested && !recorder.expired() && recorder.elapsedMs() - start < listenMs && !readerEnded()) {
            delay(tickMs)
            publish()
        }
        mark(CaptureStepKind.LISTEN, StepStatus.DONE)
    }

    private fun skipRemaining() = _progress.update { p ->
        p.copy(steps = p.steps.map { if (it.status == StepStatus.PENDING) it.copy(status = StepStatus.SKIPPED) else it })
    }

    private fun mark(kind: CaptureStepKind, status: StepStatus, detail: String? = null) {
        _progress.update { p ->
            p.copy(
                steps = p.steps.map { if (it.kind == kind) it.copy(status = status, detail = detail ?: it.detail) else it },
                elapsedMs = recorder.elapsedMs(),
            )
        }
    }

    private var lastPublish = 0L
    private fun publishThrottled() {
        val now = recorder.elapsedMs()
        if (now - lastPublish >= 200) publish()
    }

    private fun publish() {
        lastPublish = recorder.elapsedMs()
        _progress.update {
            it.copy(
                elapsedMs = recorder.elapsedMs(), listenMs = listenMs, frames = recorder.frameCount,
                bytes = recorder.byteCount, markers = recorder.snapshot().markers.size,
            )
        }
    }

    private suspend fun withContextNoCancel(block: suspend () -> Unit) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { block() }

    companion object {
        /** Standard Device Information Service strings (0x2A23..0x2A2A) and GAP name/appearance (0x2A00/0x2A01). */
        private val READ_ALLOWED = setOf("2a00", "2a01", "2a23", "2a24", "2a25", "2a26", "2a27", "2a28", "2a29", "2a2a", "2a50")

        /** Only well-known, side-effect free characteristics are read: Device Information (0x180A) and GAP (0x1800). */
        internal fun shouldRead(serviceUuid: String, characteristicUuid: String): Boolean {
            val s = CandidateMapper.shortUuid(serviceUuid).lowercase()
            val c = CandidateMapper.shortUuid(characteristicUuid).lowercase()
            return (s == "180a" || s == "1800") && c in READ_ALLOWED
        }

        internal fun deviceInfoEntry(serviceUuid: String, characteristicUuid: String, value: ByteArray): DeviceInfoEntry {
            val c = CandidateMapper.shortUuid(characteristicUuid).lowercase()
            val label = DIS_LABELS[c] ?: c
            val text = value.takeIf { v -> v.isNotEmpty() && v.all { it in 0x20..0x7E || it.toInt() == 0 } }
                ?.toString(Charsets.US_ASCII)?.trimEnd('\u0000')
            return DeviceInfoEntry("gatt:$c", label, text, value.toHex())
        }

        private val DIS_LABELS = mapOf(
            "2a00" to "Device name", "2a01" to "Appearance", "2a23" to "System ID", "2a24" to "Model number",
            "2a25" to "Serial number", "2a26" to "Firmware revision", "2a27" to "Hardware revision",
            "2a28" to "Software revision", "2a29" to "Manufacturer name", "2a2a" to "IEEE regulatory data", "2a50" to "PnP ID",
        )

        private fun initialSteps(source: CaptureSource): List<CaptureStep> = when (source) {
            is CaptureSource.Ble -> listOf(
                CaptureStepKind.ADVERTISEMENT, CaptureStepKind.CONNECT, CaptureStepKind.SERVICES,
                CaptureStepKind.DEVICE_INFO, CaptureStepKind.SUBSCRIBE, CaptureStepKind.LISTEN,
            )
            is CaptureSource.Classic -> listOf(CaptureStepKind.ADVERTISEMENT, CaptureStepKind.CONNECT, CaptureStepKind.LISTEN)
            is CaptureSource.Usb -> listOf(CaptureStepKind.USB_DESCRIPTORS, CaptureStepKind.CONNECT, CaptureStepKind.LISTEN)
            is CaptureSource.Lan -> listOf(CaptureStepKind.LAN_PROBE)
            is CaptureSource.Facts -> listOf(CaptureStepKind.ADVERTISEMENT)
        }.map { CaptureStep(it) }
    }
}
