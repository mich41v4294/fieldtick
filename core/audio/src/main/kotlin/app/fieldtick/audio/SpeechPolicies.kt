package app.fieldtick.audio

/**
 * How a new utterance joins the TTS queue. Pure, so the ordering rules are unit-tested without a TTS engine.
 *
 * Rules:
 * - **ALERT** interrupts everything *below* it. An alert already speaking with the same or a higher [severity]
 *   is not cut off: the new one queues after it. (Before this rule every alert flushed the queue, so a hotspot
 *   NOTICE raised a second after a DANGER cut the DANGER phrase off mid-word.)
 * - **REQUESTED** replaces queued periodic/requested speech, but waits behind an alert.
 * - **PERIODIC** is dropped if anything at all is speaking or queued.
 */
object SpeechQueuePolicy {
    enum class Action { FLUSH, ADD, REJECT }

    /** An utterance in flight: its priority and (for alerts) severity rank. */
    data class InFlight(val priority: SpeechPriority, val severity: Int)

    fun decide(priority: SpeechPriority, severity: Int, inFlight: Collection<InFlight>): Action = when (priority) {
        SpeechPriority.ALERT ->
            if (inFlight.any { it.priority == SpeechPriority.ALERT && it.severity >= severity }) Action.ADD else Action.FLUSH
        SpeechPriority.REQUESTED ->
            if (inFlight.any { it.priority == SpeechPriority.ALERT }) Action.ADD else Action.FLUSH
        SpeechPriority.PERIODIC -> if (inFlight.isEmpty()) Action.ADD else Action.REJECT
    }
}

/**
 * Re-binding a TTS engine that failed to initialise, never answered `onInit`, or died mid-session.
 *
 * `android.speech.tts.TextToSpeech` does not reconnect on its own: when the engine process dies,
 * `Connection.onServiceDisconnected` clears the connection and every later `speak()` returns `ERROR`
 * (frameworks/base `TextToSpeech.java`, `runAction`: "not bound to TTS engine"). The [Announcer] therefore
 * creates a fresh `TextToSpeech` after such a failure, with this backoff.
 */
object TtsRetryPolicy {
    /** Delay before re-binding attempt number [attempt] (0-based). */
    fun delayMs(attempt: Int): Long = when {
        attempt <= 0 -> 2_000L
        attempt == 1 -> 10_000L
        attempt == 2 -> 30_000L
        else -> 60_000L
    }

    /** How long `onInit` may take before the engine counts as hung (RHVoice cold start is ~1–3 s). */
    const val INIT_TIMEOUT_MS = 15_000L
}
