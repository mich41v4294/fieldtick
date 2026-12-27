package app.fieldtick.ui.detectoradd

import app.fieldtick.model.TransportKind
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueFacts

/** Builds what the GitHub detector-request form is prefilled with. Pure; never carries a serial, address or position. */
object DetectorRequestReport {
    fun transportKind(t: DetectorGuideTransport?): TransportKind? = when (t) {
        DetectorGuideTransport.BLE -> TransportKind.BLE
        DetectorGuideTransport.SPP -> TransportKind.SPP
        DetectorGuideTransport.USB -> TransportKind.USB
        DetectorGuideTransport.LAN -> TransportKind.LAN
        DetectorGuideTransport.AUDIO -> TransportKind.AUDIO
        DetectorGuideTransport.SIMULATOR, null -> null
    }

    /** The form's "How does it connect?" option: what the capture saw, else what the user chose ("Not sure" included). */
    fun transportOption(state: DetectorRequestState): String {
        val seen = transportKind(state.facts?.transport ?: state.selected?.transport)
        if (seen != null) return GitHubIssues.transportOption(seen)
        return if (state.transport == RequestTransport.NOT_SURE) GitHubIssues.DETECTOR_TRANSPORT_OPTIONS.last()
        else GitHubIssues.transportOption(transportKind(state.transport?.guide))
    }

    /** [base] supplies the app version (the form has no phone/version field; [GitHubIssues] ignores them for DETECTOR). */
    fun facts(base: IssueFacts, state: DetectorRequestState, zipAttached: Boolean = true): IssueFacts = base.copy(
        detectorModel = DetectorRequestLogic.displayModel(state.facts, state.selected, state.query),
        detectorFirmware = state.facts?.firmware.orEmpty(),
        transportOption = transportOption(state),
        capabilities = state.facts?.capabilities.orEmpty().joinToString(", "),
        summary = "Capture ZIP made by FieldTick ${base.appVersion}".trim() +
            (state.facts?.frameCount?.takeIf { it > 0 }?.let { ", $it data packets" } ?: "") +
            (state.markers.size.takeIf { it > 0 }?.let { ", $it marks" } ?: ""),
        zipAttached = zipAttached,
    )

    /** Facts for a request that was saved for later (no capture state any more, only the stored display facts). */
    fun facts(base: IssueFacts, saved: SavedRequest): IssueFacts = base.copy(
        detectorModel = saved.model,
        detectorFirmware = saved.firmware,
        transportOption = saved.transportOption,
        capabilities = saved.capabilities,
        summary = "Capture ZIP made by FieldTick ${base.appVersion}".trim(),
        zipAttached = true,
    )
}
