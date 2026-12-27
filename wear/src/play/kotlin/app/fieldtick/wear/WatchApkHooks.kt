package app.fieldtick.wear

/**
 * Google Play builds: the watch app cannot be installed or updated from the phone app (Play's
 * policies keep installs with Play), so there is no APK receiver and nothing to hand messages to.
 * Twin of the sideload source set's object of the same name.
 */
object WatchApkHooks {
    @Suppress("UNUSED_PARAMETER")
    fun onMessage(context: android.content.Context, path: String, data: ByteArray, sourceNodeId: String): Boolean = false
}
