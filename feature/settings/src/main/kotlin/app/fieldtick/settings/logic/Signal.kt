package app.fieldtick.settings.logic

/** Bluetooth signal quality buckets for an RSSI in dBm. */
enum class SignalQuality { EXCELLENT, GOOD, FAIR, WEAK;

    /** 1..4 bars. */
    val bars: Int get() = 4 - ordinal

    companion object {
        fun of(rssiDbm: Int): SignalQuality = when {
            rssiDbm >= -60 -> EXCELLENT
            rssiDbm >= -70 -> GOOD
            rssiDbm >= -82 -> FAIR
            else -> WEAK
        }
    }
}
