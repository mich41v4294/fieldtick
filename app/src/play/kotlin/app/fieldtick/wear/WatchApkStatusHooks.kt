package app.fieldtick.wear

/**
 * Google Play builds: the watch app is never installed or updated from the phone app, so the APK
 * status messages of that flow do not exist here. Twin of the sideload source set's object.
 */
object WatchApkStatusHooks {
    @Suppress("UNUSED_PARAMETER")
    fun onMessage(path: String, data: ByteArray) = Unit
}
