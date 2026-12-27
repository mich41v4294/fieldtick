package app.fieldtick.capture

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.hardware.usb.UsbManager
import android.os.SystemClock
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.detectoradd.CaptureFacts
import app.fieldtick.ui.detectoradd.CaptureGroup
import app.fieldtick.ui.detectoradd.CaptureProgress as UiProgress
import app.fieldtick.ui.detectoradd.CaptureStage
import app.fieldtick.ui.detectoradd.DetectorCapturePort
import app.fieldtick.ui.detectoradd.DetectorGuideTransport
import app.fieldtick.ui.detectoradd.RequestCandidate
import app.fieldtick.ui.detectoradd.ReviewGroup
import app.fieldtick.ui.detectoradd.WrittenCapture
import app.fieldtick.ui.diagnostics.AppDiagnosticsFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Real capture engine behind the detector request flow (see docs/design/DETECTOR_REQUEST_FLOW.md section 6.1).
 * Strictly read-only: it never sends commands to a detector. One instance per flow (the ViewModel owns it).
 */
class AndroidDetectorCapturePort(private val app: FieldTickApp) : DetectorCapturePort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val discovery = UnfilteredDiscovery(app, { app.graph.drivers }, { app.graph.audioInputDevices })
    private val candidates = ConcurrentHashMap<String, DiscoveredCandidate>()
    private val stop = MutableStateFlow(false)
    private val lock = Any()
    @Volatile private var session: DetectorCaptureSession? = null
    @Volatile private var frozen: CaptureData? = null

    private val hasher: IdHasher by lazy {
        val r = AppDiagnosticsFiles(app).redactor()
        IdHasher { r.hash(it) }
    }

    override fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>> {
        val t = when (transport) {
            DetectorGuideTransport.BLE -> CaptureTransport.BLE
            DetectorGuideTransport.SPP -> CaptureTransport.CLASSIC_BT
            DetectorGuideTransport.USB -> CaptureTransport.USB
            DetectorGuideTransport.LAN -> CaptureTransport.LAN
            DetectorGuideTransport.AUDIO -> CaptureTransport.AUDIO
            DetectorGuideTransport.SIMULATOR -> return emptyFlow()
        }
        return discovery.discover(t).map { list ->
            list.map { c ->
                candidates[c.key] = c
                RequestCandidate(c.key, c.title.orEmpty(), transport, c.known, c.knownDriverName, c.rssi, c.detail.orEmpty())
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun capture(candidate: RequestCandidate, listenSeconds: Int): Flow<UiProgress> = flow {
        reset()
        val found = candidates[candidate.id]
        if (found == null) {
            emit(UiProgress.Failed("device no longer in range", partial = false))
            return@flow
        }
        val recorder = DetectorCaptureRecorder(found.transport, CaptureLimits(), SystemClock::elapsedRealtime, System::currentTimeMillis, versionName())
        recorder.setKnownDriver(found.knownDriverId)
        val source = try {
            source(found)
        } catch (e: Exception) {
            emit(UiProgress.Failed(e.message ?: "unavailable", partial = false))
            return@flow
        }
        val s = DetectorCaptureSession(scope, source, recorder, listenMs = CaptureLimits().maxDurationMs).start()
        synchronized(lock) { session = s }
        var handedOver = false
        var lastStage: CaptureStage? = null
        var listenStart = -1L
        var lastFrames = -1
        try {
            combine(s.progress, stop) { p, st -> p to st }.transformWhile<Pair<CaptureProgress, Boolean>, UiProgress> { (p, stopped) ->
                val stage = stageOf(p)
                if (p.step(CaptureStepKind.LISTEN)?.status == StepStatus.RUNNING && listenStart < 0) listenStart = p.elapsedMs
                val listenedEnough = listenStart >= 0 && p.elapsedMs - listenStart >= listenSeconds * 1000L
                val done = p.finished || stopped || listenedEnough
                if (!done && (stage != lastStage || (stage == CaptureStage.LISTEN && p.frames != lastFrames))) {
                    lastStage = stage; lastFrames = p.frames
                    emit(UiProgress.Stage(stage, p.frames))
                }
                if (done) emit(finalEvent(s, p))
                !done
            }.collect { emit(it) }
            handedOver = true
        } finally {
            // Cancelled before the capture was handed to the guided step: do not leave the link open.
            if (!handedOver) s.cancel()
        }
    }

    private fun finalEvent(s: DetectorCaptureSession, p: CaptureProgress): UiProgress {
        val snap = s.recorder.snapshot()
        val facts = facts(snap)
        val failed = p.finished && p.outcome == CaptureOutcome.PARTIAL && snap.gatt == null && snap.usb == null && snap.lan == null
        val connectFailed = p.step(CaptureStepKind.CONNECT)?.status == StepStatus.FAILED ||
            p.step(CaptureStepKind.USB_DESCRIPTORS)?.status == StepStatus.FAILED ||
            p.step(CaptureStepKind.LAN_PROBE)?.status == StepStatus.FAILED
        return if (failed || connectFailed) {
            UiProgress.Failed(snap.errors.firstOrNull() ?: "capture failed", partial = snap.advertisements.isNotEmpty(), facts = facts)
        } else {
            UiProgress.Finished(facts)
        }
    }

    private fun stageOf(p: CaptureProgress): CaptureStage {
        val active = p.steps.firstOrNull { it.status == StepStatus.RUNNING || it.status == StepStatus.PENDING } ?: p.steps.last()
        return when (active.kind) {
            CaptureStepKind.ADVERTISEMENT -> CaptureStage.ADVERTISEMENT
            CaptureStepKind.CONNECT, CaptureStepKind.LAN_PROBE -> CaptureStage.CONNECT
            CaptureStepKind.SERVICES, CaptureStepKind.USB_DESCRIPTORS -> CaptureStage.SERVICES
            CaptureStepKind.DEVICE_INFO, CaptureStepKind.SUBSCRIBE -> CaptureStage.DEVICE_INFO
            CaptureStepKind.LISTEN -> CaptureStage.LISTEN
        }
    }

    @SuppressLint("MissingPermission")
    private fun source(c: DiscoveredCandidate): CaptureSource = when (val ep = c.endpoint) {
        is DiscoveredEndpoint.Ble -> {
            if (!SurveyPermissions.bluetoothGranted(app)) throw IllegalStateException("Bluetooth permission missing")
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IllegalStateException("Bluetooth is off")
            val ad = ep.advertisement
            val adv = CaptureAdvertisement(
                0, ad.name, ad.address, ad.rssi, ad.serviceUuids.map { it.toString() },
                ad.manufacturerData.mapValues { it.value.toHex() }, ad.serviceData.mapKeys { it.key.toString() }.mapValues { it.value.toHex() },
                c.rawAdvertisementHex,
            )
            CaptureSource.Ble(adv, AndroidGattCapturePort(app, adapter.getRemoteDevice(ad.address)))
        }
        is DiscoveredEndpoint.Spp -> {
            if (!SurveyPermissions.bluetoothGranted(app)) throw IllegalStateException("Bluetooth permission missing")
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IllegalStateException("Bluetooth is off")
            CaptureSource.Classic(AndroidSppCapturePort(adapter.getRemoteDevice(ep.address)), ep.name)
        }
        is DiscoveredEndpoint.Usb -> {
            val mgr = app.getSystemService(UsbManager::class.java) ?: throw IllegalStateException("USB unavailable")
            val dev = mgr.deviceList.values.firstOrNull { it.deviceName == ep.deviceId } ?: throw IllegalStateException("USB device was unplugged")
            CaptureSource.Usb(AndroidUsbCapturePort(app, mgr, dev))
        }
        is DiscoveredEndpoint.Lan -> CaptureSource.Lan(AndroidLanProbePort(ep))
        is DiscoveredEndpoint.Audio -> CaptureSource.Facts(CaptureTransport.AUDIO)
    }

    override fun stopListening() { stop.value = true }

    override fun mark(label: String, note: String) {
        session?.addMarker(label, note)
    }

    override suspend fun review(userNote: String): List<ReviewGroup> = withContext(Dispatchers.Default) {
        val data = freeze(userNote) ?: return@withContext emptyList()
        val preview = CapturePreviewBuilder.build(data, ShareGroup.entries.toSet(), hasher)
        preview.groups.map { g ->
            val lines = preview.files.filter { it.group == g.group }.flatMap { f -> f.lines.take(PREVIEW_LINES).map { it.text.take(PREVIEW_CHARS) } }
            ReviewGroup(
                group = CaptureGroup.valueOf(g.group.name),
                itemCount = g.itemCount,
                sizeBytes = g.sizeBytes.toLong(),
                preview = lines.take(PREVIEW_LINES).joinToString("\n"),
                removedSummary = removedSummary(g.removed),
                optional = g.optional,
            )
        }
    }

    override suspend fun writeZip(include: Set<CaptureGroup>, userNote: String): WrittenCapture = withContext(Dispatchers.IO) {
        val data = freeze(userNote) ?: throw IllegalStateException("nothing captured")
        val groups = include.mapNotNull { runCatching { ShareGroup.valueOf(it.name) }.getOrNull() }.toSet()
        val prepared = CaptureExporter.prepare(data, groups, hasher)
        val files = app.graph.dataAsync().files
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(data.createdAtWallMs))
        val file = files.newExportFile("fieldtick-detector-request-$stamp.zip")
        CaptureZipWriter.write(prepared, file)
        WrittenCapture(files.uriFor(file), file.name, file.length())
    }

    override fun reset() {
        synchronized(lock) {
            session?.cancel()
            session = null
            frozen = null
        }
        stop.value = false
    }

    /** Ends the listening, closes the link and returns the final capture with the user's note. Idempotent. */
    private suspend fun freeze(userNote: String): CaptureData? {
        val s = session
        val base = frozen ?: s?.let { it.finish(); it.await() }?.also { frozen = it } ?: return null
        return base.copy(notes = userNote.trim().take(CaptureLimits().maxNoteChars))
    }

    private fun facts(snapshot: CaptureData): CaptureFacts {
        val d = CaptureRedactor(hasher).redact(snapshot).data
        fun info(label: String) = d.deviceInfo.firstOrNull { it.label == label }?.text.orEmpty()
        val name = d.advertisements.firstOrNull { !it.name.isNullOrBlank() }?.name.orEmpty()
        val caps = buildList { if (d.gatt?.services?.any { CandidateMapper.shortUuid(it.uuid).equals("180F", true) } == true) add("Battery") }
        return CaptureFacts(
            vendor = info("Manufacturer name").ifEmpty { d.usb?.manufacturer.orEmpty() },
            model = info("Model number").ifEmpty { d.usb?.product.orEmpty() }.ifEmpty { name },
            firmware = info("Firmware revision"),
            transport = when (d.transport) {
                CaptureTransport.BLE -> DetectorGuideTransport.BLE
                CaptureTransport.CLASSIC_BT -> DetectorGuideTransport.SPP
                CaptureTransport.USB -> DetectorGuideTransport.USB
                CaptureTransport.LAN -> DetectorGuideTransport.LAN
                CaptureTransport.AUDIO -> DetectorGuideTransport.AUDIO
            },
            capabilities = caps,
            advertisedName = name,
            serviceUuids = d.advertisements.flatMap { it.serviceUuids }.distinct().map(CandidateMapper::shortUuid),
            usbVidPid = d.usb?.let { "%04X:%04X".format(it.vendorId, it.productId) }.orEmpty(),
            frameCount = d.frames.size,
        )
    }

    private fun removedSummary(removed: Map<String, Int>): String {
        if (removed.isEmpty()) return ""
        val parts = removed.entries.sortedBy { it.key }.map { (kind, n) ->
            val label = when (kind) {
                "address" -> R.string.dcap_kind_address
                "serial" -> R.string.dcap_kind_serial
                "ip", "host" -> R.string.dcap_kind_network
                "email" -> R.string.dcap_kind_email
                "coordinates" -> R.string.dcap_kind_coordinates
                else -> R.string.dcap_kind_name
            }
            app.getString(R.string.dcap_removed_item, app.getString(label), n)
        }
        return app.getString(R.string.dcap_removed, parts.joinToString(", "))
    }

    private fun versionName(): String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()

    private companion object {
        const val PREVIEW_LINES = 12
        const val PREVIEW_CHARS = 160
    }
}
