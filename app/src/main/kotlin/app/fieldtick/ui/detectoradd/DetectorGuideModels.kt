package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.session.Target

/** Transport families understood by the existing session/target layer. */
enum class DetectorGuideTransport { BLE, SPP, USB, LAN, AUDIO, SIMULATOR }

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
