package app.fieldtick.audio

/**
 * What the watch reported it plays itself (watch speaker, or earbuds paired to the watch).
 * @property ticks the watch renders Geiger ticks.
 * @property readings the watch speaks periodic readings.
 */
data class WatchCoverage(val ticks: Boolean, val readings: Boolean) {
    companion object {
        val NONE = WatchCoverage(ticks = false, readings = false)
    }
}

/**
 * De-duplication between the phone's audio and the watch speaker. Pure.
 *
 * The watch only plays ticks/readings when the phone tells it (in every live frame) that the phone's audio is
 * **not** on a headset, so with earbuds on the phone there is nothing to de-duplicate. Without earbuds the
 * phone plays through its own speaker (usually in a pocket): then, for whatever the watch covers, the phone
 * stays quiet. Alarms are never deferred: they sound on both, by design (two independent channels).
 */
object PhoneWatchAudioRules {
    private fun onOwnSpeaker(route: OutputRoute) = route == OutputRoute.SPEAKER

    fun phoneDefersTicks(route: OutputRoute, watch: WatchCoverage): Boolean = watch.ticks && onOwnSpeaker(route)

    fun phoneDefersReadings(route: OutputRoute, watch: WatchCoverage): Boolean = watch.readings && onOwnSpeaker(route)
}
