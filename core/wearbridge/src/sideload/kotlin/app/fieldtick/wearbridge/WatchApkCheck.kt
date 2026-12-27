package app.fieldtick.wearbridge

/**
 * The pre-flight check for an APK the user picked to install on the watch: it must be FieldTick
 * itself and signed with the same key as the phone app (the Wear Data Layer only connects phone and
 * watch app that share package name *and* signing key). Pure — the app feeds in what
 * `PackageManager` reports, so the rules are unit-testable.
 */
object WatchApkCheck {
    enum class Verdict {
        OK,

        /** The file could not be parsed as an installable package at all. */
        UNREADABLE,

        /** A different application than FieldTick. */
        WRONG_PACKAGE,

        /** No signature at all (an unsigned release build) — Android refuses to install it. */
        NOT_SIGNED,

        /** Signed with another key than the phone app: it would install nowhere it matters, or never talk to the phone. */
        DIFFERENT_KEY,
    }

    /**
     * @param expectedPackage the phone app's package name (the watch app shares it)
     * @param apkPackage the picked APK's package name, null when it could not be parsed
     * @param ownSigners SHA-256 digests (hex) of the phone app's signing certificates
     * @param apkSigners the same for the picked APK, empty when unsigned
     */
    fun verdict(expectedPackage: String, apkPackage: String?, ownSigners: Set<String>, apkSigners: Set<String>): Verdict = when {
        apkPackage == null -> Verdict.UNREADABLE
        apkPackage != expectedPackage -> Verdict.WRONG_PACKAGE
        apkSigners.isEmpty() -> Verdict.NOT_SIGNED
        ownSigners.isNotEmpty() && apkSigners != ownSigners -> Verdict.DIFFERENT_KEY
        else -> Verdict.OK
    }
}
