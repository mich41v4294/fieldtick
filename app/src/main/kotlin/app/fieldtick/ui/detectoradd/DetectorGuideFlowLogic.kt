package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability

/** Pure flow decisions shared by the screen and its focused tests. */
object DetectorGuideFlowLogic {
    /** Rock and custom observations are universal. Every other suggestion is gated by capabilities. */
    fun suggestedActions(capabilities: Capabilities?): List<DetectorGuideActionKind> = buildList {
        add(DetectorGuideActionKind.ROCK)
        add(DetectorGuideActionKind.CUSTOM)
        if (capabilities.has(Capability.SETTINGS_BACKUP)) add(DetectorGuideActionKind.SETTINGS)
        if (capabilities.has(Capability.DEVICE_ALARM_LEVELS) ||
            capabilities.has(Capability.SOUND_CONTROL) ||
            capabilities.has(Capability.VIBRATION_CONTROL) ||
            capabilities.has(Capability.ALERT_SOURCES)
        ) add(DetectorGuideActionKind.ALARMS)
        if (capabilities.has(Capability.SPECTRUM)) add(DetectorGuideActionKind.SPECTRUM)
        if (capabilities.has(Capability.LOCATOR_BEEP)) add(DetectorGuideActionKind.LOCATOR)
        if (capabilities.has(Capability.DISPLAY_CONTROL)) add(DetectorGuideActionKind.DISPLAY)
    }

    fun beginAction(
        id: String,
        kind: DetectorGuideActionKind,
        title: String,
        instruction: String,
        before: DetectorGuideSnapshot?,
        nowWallMs: Long,
    ): DetectorGuideAction = DetectorGuideAction(
        id = id,
        kind = kind,
        title = title,
        instruction = instruction,
        createdAtWallMs = nowWallMs,
        before = before,
    )

    fun finishAction(
        action: DetectorGuideAction,
        note: String,
        after: DetectorGuideSnapshot?,
    ): DetectorGuideAction = action.copy(after = after, note = note, skipped = false)

    fun skipAction(action: DetectorGuideAction, after: DetectorGuideSnapshot? = null): DetectorGuideAction =
        action.copy(after = after ?: action.after, skipped = true)

    private fun Capabilities?.has(capability: Capability): Boolean = this != null && capability in supported
}
