package app.fieldtick.adb

/**
 * Why an ADB operation failed, as a stable code. The module returns English `detail` text for logs
 * and diagnostics; the app maps these codes to its own (en/cs/sk) strings.
 */
enum class AdbFailure {
    /** The watch rejected this phone's ADB key (not paired / pairing was revoked). */
    NOT_PAIRED,

    /** The 6-digit pairing code was wrong or expired. */
    WRONG_CODE,

    /** This device cannot export TLS keying material, so wireless pairing cannot work on it. */
    PAIRING_UNSUPPORTED,

    /** The pairing protocol itself failed (TLS, framing, decrypt). */
    PAIRING_FAILED,

    /** Connection refused / no route: wrong address or port, Wireless debugging off, other network. */
    UNREACHABLE,

    /** The watch did not answer in time. */
    TIMEOUT,

    /** The connection dropped (watch went to sleep, Wi-Fi lost, ...). */
    CONNECTION_LOST,

    /** The picked file is not an APK. */
    NOT_AN_APK,

    /** The APK exceeds [AdbInstaller.MAX_APK_BYTES]. */
    TOO_LARGE,

    /** Signed with a different key than the installed build (INSTALL_FAILED_UPDATE_INCOMPATIBLE etc.). */
    UPDATE_INCOMPATIBLE,

    /** Older than the installed build (INSTALL_FAILED_VERSION_DOWNGRADE). */
    VERSION_DOWNGRADE,

    /** Not enough free storage on the watch. */
    INSUFFICIENT_STORAGE,

    /** The package could not be parsed or is otherwise invalid (INSTALL_PARSE_FAILED_*, INSTALL_FAILED_INVALID_APK). */
    INVALID_PACKAGE,

    /** The watch's Android is older than the APK's minSdk (INSTALL_FAILED_OLDER_SDK). */
    OLDER_SDK,

    /** `pm` finished without printing a result. */
    NO_RESULT,

    /** `pm` refused with a code this module has no specific mapping for (see the detail). */
    REFUSED,

    /** The caller cancelled. */
    CANCELLED,
}
