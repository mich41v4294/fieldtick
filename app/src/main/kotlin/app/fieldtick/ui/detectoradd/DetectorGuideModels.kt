package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target

/** The five pages of the detector-addition assistant. */
enum class DetectorGuideStep { DRIVER, CONNECTION, OBSERVATIONS, ACTIONS, REPORT }

/** Transport families understood by the existing session/target layer. */
enum class DetectorGuideTransport { BLE, SPP, USB, LAN, AUDIO, SIMULATOR }

/** A registered driver or a saved custom configuration offered by the assistant. */
data class DetectorGuideDriverChoice(
    val key: String,
    val driverId: String,
    val displayName: String,
    val vendor: String,
    val transports: List<DetectorGuideTransport>,
    val configId: String? = null,
    val configJson: String? = null,
    val experimental: Boolean = false,
)

/** Manual endpoint and optional driver-specific JSON used when automatic discovery is not enough. */
data class DetectorGuideManualConfig(
    val driverId: String = "",
    val displayName: String = "",
    val transport: DetectorGuideTransport = DetectorGuideTransport.BLE,
    /** Bluetooth address, USB device id, LAN host, or audio input key, depending on [transport]. */
    val endpoint: String = "",
    val port: String = "7601",
    /** USB vendor/product ids, written in hexadecimal. */
    val vendorId: String = "",
    val productId: String = "",
    /** Audio input numeric id; used only for [DetectorGuideTransport.AUDIO]. */
    val audioInputId: String = "",
    /** Optional explicit LAN URL; otherwise the driver's HTTP path is used. */
    val url: String = "",
    val configJson: String = "{}",
    /** Saved custom configuration id, when one was picked from the list. */
    val configId: String? = null,
)

data class DetectorGuideReading(
    val wallMs: Long,
    val cps: Double?,
    val doseRateMicroSvH: Double?,
    val doseRateDerived: Boolean = false,
)

data class DetectorGuideEvent(
    val wallMs: Long,
    val kind: String,
    val text: String,
)

enum class DetectorGuideObservationKind { READING, EVENT, CONNECTION, ERROR, NOTE }

data class DetectorGuideObservation(
    val wallMs: Long,
    val kind: DetectorGuideObservationKind,
    val text: String,
)

/** A point-in-time observation attached to an action note. */
data class DetectorGuideSnapshot(
    val wallMs: Long,
    val reading: DetectorGuideReading? = null,
    val events: List<DetectorGuideEvent> = emptyList(),
    val settingsJson: String? = null,
)

/** Open-ended action: the user chooses what to do and writes what happened. */
data class DetectorGuideAction(
    val id: String,
    val kind: DetectorGuideActionKind,
    val title: String,
    val instruction: String,
    val createdAtWallMs: Long,
    val before: DetectorGuideSnapshot? = null,
    val after: DetectorGuideSnapshot? = null,
    val note: String = "",
    val skipped: Boolean = false,
)

enum class DetectorGuideActionKind { ROCK, CUSTOM, SETTINGS, ALARMS, SPECTRUM, LOCATOR, DISPLAY }

/** Everything needed to make a privacy-safe developer report. */
data class DetectorGuideReport(
    val startedAtWallMs: Long,
    val createdAtWallMs: Long,
    val driverId: String,
    val driverName: String,
    val transport: String,
    val target: Target?,
    val identity: DetectorIdentity?,
    val capabilities: Capabilities?,
    val readings: List<DetectorGuideReading>,
    val events: List<DetectorGuideEvent>,
    val observations: List<DetectorGuideObservation>,
    val actions: List<DetectorGuideAction>,
    val logs: List<String>,
    val settingsJson: String?,
    val appSettingsJson: String?,
    val diagnostics: String,
)

/** State rendered by the Compose route. Lists are bounded by the ViewModel. */
data class DetectorGuideUiState(
    val step: DetectorGuideStep = DetectorGuideStep.DRIVER,
    val drivers: List<DetectorGuideDriverChoice> = emptyList(),
    val manual: DetectorGuideManualConfig = DetectorGuideManualConfig(),
    /** True while the picker's "New detector" option drives a brand-new manual selection. */
    val manualSelected: Boolean = false,
    val link: LinkState = LinkState.DISCONNECTED,
    val target: Target? = null,
    val identity: DetectorIdentity? = null,
    val capabilities: Capabilities? = null,
    val latestReading: DetectorGuideReading? = null,
    val readings: List<DetectorGuideReading> = emptyList(),
    val observations: List<DetectorGuideObservation> = emptyList(),
    val events: List<DetectorGuideEvent> = emptyList(),
    val actions: List<DetectorGuideAction> = emptyList(),
    val activeActionId: String? = null,
    val logs: List<String> = emptyList(),
    val settingsJson: String? = null,
    val busy: Boolean = false,
    val manualError: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val lastReportName: String? = null,
    val lastReportSizeBytes: Long? = null,
) {
    val activeAction: DetectorGuideAction? get() = actions.firstOrNull { it.id == activeActionId }
    val connected: Boolean get() = link == LinkState.CONNECTED && identity != null
}
