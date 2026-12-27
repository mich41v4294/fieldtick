package app.fieldtick.ui.detectoradd

import android.net.Uri
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Transport families the flow asks about. [NOT_SURE] is the "I do not know" answer of step 1. */
enum class RequestTransport(val guide: DetectorGuideTransport?) {
    BLE(DetectorGuideTransport.BLE),
    SPP(DetectorGuideTransport.SPP),
    USB(DetectorGuideTransport.USB),
    LAN(DetectorGuideTransport.LAN),
    AUDIO(DetectorGuideTransport.AUDIO),
    NOT_SURE(null),
}

/** A device found by the unfiltered discovery. [known] is true when a registered driver already matches it. */
data class RequestCandidate(
    val id: String,
    val title: String,
    val transport: DetectorGuideTransport,
    val known: Boolean = false,
    val driverName: String? = null,
    val signalDbm: Int? = null,
    /** One line of non-identifying facts ("USB 1234:abcd", "3 services"). Never a MAC, serial or IP address. */
    val detail: String = "",
)

enum class CaptureStage { ADVERTISEMENT, CONNECT, SERVICES, DEVICE_INFO, LISTEN }

/** Facts the capture learned. Must never contain a serial number, a MAC/IP address or a location. */
data class CaptureFacts(
    val vendor: String = "",
    val model: String = "",
    val firmware: String = "",
    val transport: DetectorGuideTransport? = null,
    val capabilities: List<String> = emptyList(),
    val advertisedName: String = "",
    val serviceUuids: List<String> = emptyList(),
    val usbVidPid: String = "",
    val frameCount: Int = 0,
)

sealed interface CaptureProgress {
    /** [stage] has just started; earlier stages are done. */
    data class Stage(val stage: CaptureStage, val frames: Int = 0) : CaptureProgress
    data class Finished(val facts: CaptureFacts) : CaptureProgress
    /** [partial] is true when something (for example the advertisement) was still captured. */
    data class Failed(val reason: String, val partial: Boolean, val facts: CaptureFacts = CaptureFacts()) : CaptureProgress
}

enum class CaptureGroup { ADVERTISEMENT, SERVICES, DEVICE_INFO, RAW_FRAMES, MARKERS, READINGS, LOGS, APP_SETTINGS, NOTES }

/** One block of the review step. [preview] is ALREADY redacted; [removedSummary] says what was replaced by codes. */
data class ReviewGroup(
    val group: CaptureGroup,
    val itemCount: Int,
    val sizeBytes: Long,
    val preview: String,
    val removedSummary: String = "",
    /** False for groups the user cannot untick (without them the ZIP is useless). */
    val optional: Boolean = true,
)

data class WrittenCapture(val uri: Uri, val fileName: String, val sizeBytes: Long)

/** What the UI needs from the capture engine. See docs/design/DETECTOR_REQUEST_FLOW.md section 6. */
interface DetectorCapturePort {
    /** Cold flow: collecting starts an unfiltered discovery, cancelling stops it. Emits the full current list. */
    fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>>
    /** Cold flow: read-only capture (never writes to the device). Ends with [CaptureProgress.Finished] or [CaptureProgress.Failed]. */
    fun capture(candidate: RequestCandidate, listenSeconds: Int): Flow<CaptureProgress>
    /** Ends the running capture early: the flow returned by [capture] then emits [CaptureProgress.Finished] with what was seen. */
    fun stopListening()
    fun mark(label: String, note: String)
    suspend fun review(userNote: String): List<ReviewGroup>
    suspend fun writeZip(include: Set<CaptureGroup>, userNote: String): WrittenCapture
    fun reset()
}

/** Scripted engine for previews, tests and builds where the real capture engine is not wired in yet. */
class FakeDetectorCapturePort(
    private val candidates: List<RequestCandidate> = listOf(
        RequestCandidate("fake-1", "Example EX-100", DetectorGuideTransport.BLE, signalDbm = -61, detail = "3 services"),
        RequestCandidate("fake-2", "Radiacode", DetectorGuideTransport.BLE, known = true, driverName = "RadiaCode", signalDbm = -48),
    ),
    private val facts: CaptureFacts = CaptureFacts(
        vendor = "Example", model = "EX-100", firmware = "1.2", transport = DetectorGuideTransport.BLE,
        capabilities = listOf("Count rate", "Battery"), advertisedName = "Example EX-100", frameCount = 212,
    ),
    private val failCapture: Boolean = false,
    private val stepDelayMs: Long = 0,
) : DetectorCapturePort {
    val markers = mutableListOf<Pair<String, String>>()
    var resets = 0
        private set
    var lastIncluded: Set<CaptureGroup> = emptySet()
        private set

    override fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>> = flow {
        emit(candidates.filter { it.transport == transport })
    }

    override fun capture(candidate: RequestCandidate, listenSeconds: Int): Flow<CaptureProgress> = flow {
        for (stage in CaptureStage.entries) {
            emit(CaptureProgress.Stage(stage))
            if (stepDelayMs > 0) delay(stepDelayMs)
        }
        emit(if (failCapture) CaptureProgress.Failed("connection refused", partial = true, facts = facts.copy(frameCount = 0)) else CaptureProgress.Finished(facts))
    }

    var stopped = 0
        private set

    override fun stopListening() {
        stopped++
    }

    override fun mark(label: String, note: String) {
        markers += label to note
    }

    override suspend fun review(userNote: String): List<ReviewGroup> = listOf(
        ReviewGroup(CaptureGroup.ADVERTISEMENT, 1, 120, "name: Example EX-100", "address replaced by a code", optional = false),
        ReviewGroup(CaptureGroup.SERVICES, 4, 400, "180A, FFE0"),
        ReviewGroup(CaptureGroup.RAW_FRAMES, facts.frameCount, 9_000, "t=0.1 hex=aa55..."),
        ReviewGroup(CaptureGroup.NOTES, if (userNote.isBlank()) 0 else 1, userNote.length.toLong(), userNote),
    )

    override suspend fun writeZip(include: Set<CaptureGroup>, userNote: String): WrittenCapture {
        lastIncluded = include
        return WrittenCapture(Uri.parse("content://fake/capture.zip"), "fieldtick-detector-request-fake.zip", 4_321)
    }

    override fun reset() {
        resets++
        markers.clear()
    }
}
