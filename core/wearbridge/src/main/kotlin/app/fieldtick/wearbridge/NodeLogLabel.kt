package app.fieldtick.wearbridge

/**
 * How a Wear Data Layer node (the phone or the watch) is named in logcat. Release builds show only the first
 * [ID_CHARS] characters of its id: no display name, which often ends in part of the device's Bluetooth address, and
 * logcat ends up in system bug reports. Debuggable builds show the display name and the full id.
 */
object NodeLogLabel {
    const val ID_CHARS = 4

    fun of(id: String?, displayName: String?, debuggable: Boolean): String =
        if (debuggable) "${displayName ?: "?"} (${id ?: "?"})" else "node ${id?.take(ID_CHARS) ?: "?"}…"
}
