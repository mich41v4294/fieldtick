package app.fieldtick.service

/** Which optional foreground-service types a start may use; pure so the "already held" rules are testable. */
internal data class ForegroundTypePlan(val location: Boolean, val microphone: Boolean) {
    companion object {
        /**
         * Returns null when an audio survey cannot (keep) run. A type already held is never dropped just because
         * a later start came from the background (Android 14 forbids acquiring the microphone type there, but
         * keeping it is fine), so a background restart must not stop a running audio survey.
         */
        fun decide(
            userVisible: Boolean, isAudio: Boolean, fineLocation: Boolean, recordAudio: Boolean,
            locationHeld: Boolean, microphoneHeld: Boolean,
        ): ForegroundTypePlan? {
            val microphone = isAudio && ((userVisible && recordAudio) || (microphoneHeld && recordAudio))
            if (isAudio && !microphone) return null
            return ForegroundTypePlan(
                location = (userVisible && fineLocation) || locationHeld,
                microphone = microphone,
            )
        }
    }
}
