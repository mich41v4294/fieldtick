package app.fieldtick.ui.detectoradd

/** The six steps of "Request support for a detector", in order. */
enum class RequestStep {
    /** Check whether it is already supported, say how it connects, and consent to what is collected. */
    START,
    DISCOVER,
    /** Automatic capture, then the optional guided actions. */
    CAPTURE,
    REVIEW,
    REPORT,
    NEXT;

    /** 1-based number shown as "Step n of 6". */
    val number: Int get() = ordinal + 1

    companion object {
        val COUNT: Int = entries.size
    }
}

enum class CapturePhase { RUNNING, GUIDED, FAILED }

/** The guided actions of the capture step: device-agnostic prompts that place a marker in the raw capture. */
enum class GuidedAction { PRESS_BUTTON, CHANGE_MODE, SOURCE, RESET_DOSE }

data class RequestMarker(val atMs: Long, val action: GuidedAction?, val note: String)

enum class ReportPhase { IDLE, SAVING, SAVED, FAILED }

data class DetectorRequestState(
    val step: RequestStep = RequestStep.START,
    val transport: RequestTransport? = null,
    val query: String = "",
    val consent: Boolean = false,
    val precheck: SupportCheckResult = SupportCheckResult.TooShort,
    /** The user saw the "already supported" answer and chose to continue anyway. */
    val precheckOverridden: Boolean = false,
    val candidates: List<RequestCandidate> = emptyList(),
    val discovering: Boolean = false,
    /** The scan ran out its time ([DetectorRequestViewModel.DISCOVER_TIMEOUT_MS]) without a result: step 2 shows the empty state. */
    val discoverTimedOut: Boolean = false,
    val selected: RequestCandidate? = null,
    /** A discovered device that a registered driver already matches (step 2 asks what to do). */
    val knownPicked: RequestCandidate? = null,
    val capturePhase: CapturePhase = CapturePhase.RUNNING,
    val stage: CaptureStage? = null,
    val stagesDone: Set<CaptureStage> = emptySet(),
    val frames: Int = 0,
    val elapsedSeconds: Int = 0,
    val facts: CaptureFacts? = null,
    val failReason: String? = null,
    val markers: List<RequestMarker> = emptyList(),
    val review: List<ReviewGroup> = emptyList(),
    val reviewLoading: Boolean = false,
    val excluded: Set<CaptureGroup> = emptySet(),
    val note: String = "",
    val report: ReportPhase = ReportPhase.IDLE,
    val written: WrittenCapture? = null,
    val savedForLater: Boolean = false,
    /** The previous list of "saved for later" requests (shown on the start page). */
    val saved: List<SavedRequest> = emptyList(),
    /** True after a process restart dropped a capture that was in progress. */
    val resumed: Boolean = false,
) {
    val included: Set<CaptureGroup> get() = DetectorRequestLogic.included(review, excluded)
    val hasCapture: Boolean get() = facts != null
}

/** Pure decisions of the flow, shared by the ViewModel and the screen and covered by unit tests. */
object DetectorRequestLogic {
    const val LISTEN_SECONDS = 30
    const val MAX_NOTE = 600

    /** Whether the primary button of the current step is enabled. */
    fun canContinue(s: DetectorRequestState): Boolean = when (s.step) {
        RequestStep.START -> s.transport != null && s.consent && !blockedByPrecheck(s)
        RequestStep.DISCOVER -> s.selected != null
        RequestStep.CAPTURE -> s.capturePhase != CapturePhase.RUNNING && s.hasCapture
        RequestStep.REVIEW -> !s.reviewLoading && s.review.isNotEmpty() && s.included.isNotEmpty()
        RequestStep.REPORT -> s.written != null && s.report != ReportPhase.SAVING
        RequestStep.NEXT -> false
    }

    /** "FieldTick already supports it": the user must pick "continue anyway" before the flow goes on. */
    fun blockedByPrecheck(s: DetectorRequestState): Boolean =
        (s.precheck is SupportCheckResult.Supported || s.precheck is SupportCheckResult.Experimental) && !s.precheckOverridden

    fun next(step: RequestStep): RequestStep = RequestStep.entries.getOrElse(step.ordinal + 1) { step }

    /** Back never leaves a finished capture behind: from REVIEW it returns to the guided actions. */
    fun previous(step: RequestStep): RequestStep? = RequestStep.entries.getOrNull(step.ordinal - 1)

    /** The groups that go into the ZIP: everything reviewed, minus what the user unticked (mandatory groups stay). */
    fun included(review: List<ReviewGroup>, excluded: Set<CaptureGroup>): Set<CaptureGroup> =
        review.filter { !it.optional || it.group !in excluded }.map { it.group }.toSet()

    /**
     * After the process died the capture is gone: a flow that had passed discovery restarts at discovery, one that
     * had not started stays where it was. Step and answers survive in the saved state; captured data does not.
     */
    fun resumeStep(saved: RequestStep, transportKnown: Boolean, hasCapture: Boolean): RequestStep = when {
        saved == RequestStep.START -> RequestStep.START
        saved == RequestStep.DISCOVER -> if (transportKnown) RequestStep.DISCOVER else RequestStep.START
        saved == RequestStep.NEXT -> RequestStep.NEXT
        hasCapture -> saved
        transportKnown -> RequestStep.DISCOVER
        else -> RequestStep.START
    }

    /** Where leaving the flow needs a confirmation: once something was captured that would be thrown away. */
    fun needsLeaveConfirmation(s: DetectorRequestState): Boolean =
        (s.step == RequestStep.CAPTURE || s.step == RequestStep.REVIEW || s.step == RequestStep.REPORT) &&
            (s.hasCapture || s.capturePhase == CapturePhase.RUNNING) && !s.savedForLater && s.report != ReportPhase.SAVED

    /** Detector name for the GitHub form and the duplicate search: vendor and model, without repeating the vendor. */
    fun displayModel(facts: CaptureFacts?, candidate: RequestCandidate?, typed: String): String {
        val vendor = facts?.vendor.orEmpty().trim()
        val model = facts?.model.orEmpty().trim()
        val fromFacts = when {
            model.isEmpty() -> vendor
            vendor.isEmpty() || model.startsWith(vendor, ignoreCase = true) -> model
            else -> "$vendor $model"
        }
        return fromFacts.ifBlank { facts?.advertisedName.orEmpty().trim() }
            .ifBlank { candidate?.title.orEmpty().trim() }
            .ifBlank { typed.trim() }
    }

    /** Scan-empty decision: the user says the detector IS already supported -> bug form; otherwise this flow. */
    fun scanEmptyTarget(alreadySupported: Boolean): ScanEmptyTarget =
        if (alreadySupported) ScanEmptyTarget.BUG_FORM else ScanEmptyTarget.REQUEST_FLOW

    /** Which GitHub form a click on an Experimental badge leads to. */
    fun experimentalTarget(notWorking: Boolean): ScanEmptyTarget =
        if (notWorking) ScanEmptyTarget.REQUEST_FLOW else ScanEmptyTarget.BUG_FORM
}

enum class ScanEmptyTarget { REQUEST_FLOW, BUG_FORM }
