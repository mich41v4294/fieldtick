package app.fieldtick.linegeiger.ui

import app.fieldtick.detector.linegeiger.GeigerTube
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerParser
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.ParsedLine
import app.fieldtick.detector.linegeiger.RegexValidation
import app.fieldtick.detector.linegeiger.RegexValidator
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig

/** Snapshot of the text-line Geiger configuration screen. */
data class LineGeigerConfigUiState(
    val editingId: String? = null,
    val displayName: String = LineGeigerPreset.MIGHTY_OHM.displayName,
    val config: LineGeigerConfig = LineGeigerConfig.DEFAULT,
    val sampleLine: String = LineGeigerPreset.MIGHTY_OHM.sampleLine,
    val savedConfigs: List<SavedLineGeigerConfig> = emptyList(),
) {
    /** Non-null when [LineGeigerPreset.CUSTOM] is active and the regex is invalid or unsafe. */
    val regexError: String?
        get() = if (config.preset == LineGeigerPreset.CUSTOM) {
            (RegexValidator.validate(config.customRegex) as? RegexValidation.Invalid)?.error
        } else {
            null
        }

    /** Validation problems across the entire config (empty = ready to save). */
    val validationErrors: List<String> get() = config.validate()

    /** True when the current display name and config are valid to persist. */
    val canSave: Boolean get() = displayName.isNotBlank() && validationErrors.isEmpty()

    /** Live parse result for [sampleLine] using the active preset or custom regex. */
    val testResult: ParsedLine
        get() = LineGeigerParser(config).parse(sampleLine)
}

/** User actions emitted by [LineGeigerConfigScreen]. */
interface LineGeigerConfigActions {
    fun back()
    fun setDisplayName(value: String)
    fun selectPreset(preset: LineGeigerPreset)
    fun setCustomRegex(value: String)
    fun selectTube(tube: GeigerTube)
    fun setCustomCpmPerMicroSvH(value: Double)
    fun setBaudRate(value: Int)
    fun setInitCommand(value: String)
    fun setPollCommand(value: String)
    fun setPollIntervalMs(value: Long)
    fun setSampleLine(value: String)
    fun usePresetSample()
    fun save()
    fun loadSaved(entry: SavedLineGeigerConfig)
    fun deleteSaved(id: String)
    fun exportJson()
    fun importJson()
}
