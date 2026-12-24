package app.fieldtick.ui.diagnostics

import app.fieldtick.R
import app.fieldtick.audiopulse.android.AudioInputConnection
import app.fieldtick.ui.connect.TextResolver

/** Localizes the stable, human-readable audio link diagnostics written by [AudioInputConnection]. */
internal object AudioDiagnosticMessages {
    private val routeChanged = Regex("^input route changed to (.*)$")
    private val feedbackDetected = Regex(
        "^own tick sounds detected in the input \\(route latency ([0-9.]+) ms\\); echoes are being rejected$",
    )
    private val noisy = Regex("^noisy surroundings: ([0-9.]+) % of the time masked, counts less precise$")
    private val rejectedClicks = Regex(
        "^many clicks rejected as not speaker-like \\((\\d+) vs (\\d+) counted\\): " +
            "the counter's clicks may be broadband; lower 'tonality' or use a cable$",
    )

    /** Returns null for diagnostics owned by another driver, leaving their original text intact. */
    fun localize(message: String, text: TextResolver): String? {
        when (message) {
            "the system is silencing the microphone (privacy toggle or another app)" ->
                return text.get(R.string.audio_diag_microphone_silenced)
            "microphone available again" -> return text.get(R.string.audio_diag_microphone_available)
            "own tick echoes gone" -> return text.get(R.string.audio_diag_feedback_gone)
            "audio input is silent: no readings until a signal returns" ->
                return text.get(R.string.audio_diag_input_silent)
            "too little live time in this interval (input gap or noise)" ->
                return text.get(R.string.audio_diag_little_live_time)
            "input saturated (clipping): rate is a lower bound" ->
                return text.get(R.string.audio_diag_saturated)
            "count rate at the dead-time limit: rate is a lower bound" ->
                return text.get(R.string.audio_diag_dead_time_limit)
        }
        routeChanged.matchEntire(message)?.let { match ->
            return text.get(R.string.audio_diag_route_changed, match.groupValues[1])
        }
        feedbackDetected.matchEntire(message)?.let { match ->
            return text.get(R.string.audio_diag_feedback_detected, match.groupValues[1])
        }
        noisy.matchEntire(message)?.let { match ->
            return text.get(R.string.audio_diag_noisy, match.groupValues[1])
        }
        rejectedClicks.matchEntire(message)?.let { match ->
            return text.get(
                R.string.audio_diag_rejected_clicks,
                match.groupValues[1],
                match.groupValues[2],
            )
        }
        return null
    }
}
