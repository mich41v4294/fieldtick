package app.fieldtick.live.rock

import app.fieldtick.model.DisplayConfig

object RockWizardSamples {
    fun prepare(display: DisplayConfig = DisplayConfig()) = RockWizardUiState(step = WizardStep.PREPARE, display = display, deviceModel = "RC-110")
    fun prepareDone() = prepare().copy(caseRemoved = true, bagged = true, sensorMarkFound = true)
    fun prepareOutcrop() = prepareDone().copy(geometry = WizardGeometry.OUTCROP)
    fun backgroundStale() = RockWizardUiState(
        step = WizardStep.BACKGROUND, background = WizardBackground.STALE, backgroundAgeMs = 95 * 60_000L,
        backgroundCps = 9.4, backgroundMicroSvH = 0.12,
    )
    fun backgroundCapturing() = backgroundStale().copy(backgroundCapture = 0.42f, backgroundCps = 10.1)
    fun backgroundOk() = backgroundStale().copy(background = WizardBackground.OK, backgroundAgeMs = 2 * 60_000L)
    fun search() = RockWizardUiState(
        step = WizardStep.SEARCH, cps = 412.0, doseRateMicroSvH = 5.3, ratio = 43.8, sigma = 120.0, intensity = 0.82f,
        peakCps = 455.0, peakRatio = 48.0, background = WizardBackground.OK,
    )
    fun measuring() = RockWizardUiState(
        step = WizardStep.MEASURE, elapsedMs = 75_000, accumulatedMs = 68_000, progress = 0.38f, netCps = 402.6, netCpsSigma = 2.5,
        ratio = 43.1, relErrPct = 0.6,
    )
    fun extending() = measuring().copy(accumulatedMs = 214_000, elapsedMs = 222_000, progress = 0.8f, netCps = 3.2, netCpsSigma = 0.4, ratio = 1.34, relErrPct = 3.6)
    fun result(display: DisplayConfig = DisplayConfig()) = RockWizardUiState(
        step = WizardStep.RESULT, display = display,
        result = WizardResult(
            netMicroSvH = 5.21, netMicroSvHSigma = 0.04, grossMicroSvH = 5.33, netCps = 402.6, netCpsSigma = 1.6, ratio = 43.1,
            significance = 250.0, accumulatedMs = 181_000, deviceModel = "RC-110", compliant = true,
            flags = emptyList(),
            spectrum = WizardSpectrum(WizardHint.URANIUM, WizardHintConfidence.MEDIUM, uShare = 0.86, thShare = 0.09, kShare = 0.05),
            rankText = "#2 of 14 standard measurements", saved = true,
        ),
    )
    fun resultNonStandard() = result().copy(
        result = result().result!!.copy(
            compliant = false, flags = listOf(WizardFlag.CASE_ON, WizardFlag.TOO_SHORT, WizardFlag.NOT_BAGGED),
            spectrum = null, spectrumPending = true, rankText = null,
            repeat = WizardRepeat(-27.0, reproducible = false),
        ),
    )
}
