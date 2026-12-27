package app.fieldtick.adb

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Install this APK on the watch over ADB": connect, stream the file to the package manager over an
 * `exec:`/`abb_exec:` stream and interpret the report.
 *
 * The command is chosen the way `adb install` itself chooses it, from the features the watch
 * advertises: `abb_exec:package install ...` (Android 11+ `abb`), else `exec:cmd package install ...`.
 * `exec:` (unlike `shell:`) gives a raw, binary-safe pipe — a `shell:` stream may allocate a pty and
 * rewrite bytes. `-S <size>` tells the package manager exactly how many bytes follow, so no EOF
 * signalling is needed and the stream stays open until the *watch* prints its verdict and closes it
 * (ADB v1 has no half-close). No `-d`: a downgrade is refused and reported, not forced.
 */
object AdbInstaller {
    /** Same cap as the Data Layer transfer: no watch app is anywhere near this. */
    const val MAX_APK_BYTES = 64L * 1024 * 1024

    sealed interface InstallOutcome {
        data class Success(val report: String) : InstallOutcome
        data class NotPaired(val detail: String) : InstallOutcome
        data class Failed(val reason: AdbFailure, val detail: String) : InstallOutcome
    }

    /**
     * Lets another thread (the UI's Cancel) abort a running [installApk]: closing the client's
     * sockets unblocks every blocking call at once.
     */
    class CancelToken {
        private val cancelled = AtomicBoolean(false)

        @Volatile private var client: AdbClient? = null

        val isCancelled: Boolean get() = cancelled.get()

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) runCatching { client?.close() }
        }

        internal fun attach(c: AdbClient) {
            client = c
            if (cancelled.get()) runCatching { c.close() }
        }
    }

    /**
     * Installs [apk] on the watch at [host]:[port]. Blocking; run off the main thread.
     * [onProgress] receives (bytes handed to the connection, total).
     */
    @JvmOverloads
    fun installApk(
        host: String,
        port: Int,
        keyRing: AdbKeyRing,
        apk: ByteArray,
        onProgress: (bytesSent: Int, totalBytes: Int) -> Unit = { _, _ -> },
        connectTimeoutMs: Int = 10_000,
        ioTimeoutMs: Int = 60_000,
        resultTimeoutMs: Int = 180_000,
        cancel: CancelToken = CancelToken(),
    ): InstallOutcome {
        if (!looksLikeApk(apk)) return InstallOutcome.Failed(AdbFailure.NOT_AN_APK, "That file isn't an APK.")
        if (apk.size.toLong() > MAX_APK_BYTES) return InstallOutcome.Failed(AdbFailure.TOO_LARGE, "That file is too large to be a watch app.")
        val client = AdbClient(host, port, keyRing, connectTimeoutMs, ioTimeoutMs)
        cancel.attach(client)
        return try {
            when (val connect = client.connect(connectTimeoutMs)) {
                is AdbClient.ConnectResult.NotPaired -> InstallOutcome.NotPaired(connect.detail)
                is AdbClient.ConnectResult.Failed -> InstallOutcome.Failed(connect.reason, connect.detail)
                is AdbClient.ConnectResult.Connected -> {
                    val stream = client.openShell(installDestination(client.serverFeatures, apk.size), ioTimeoutMs)
                    stream.write(apk, ioTimeoutMs, onProgress)
                    val report = String(stream.readUntilClosed(resultTimeoutMs), Charsets.UTF_8).trim()
                    parseInstallReport(report)
                }
            }.let { if (cancel.isCancelled) InstallOutcome.Failed(AdbFailure.CANCELLED, "Cancelled.") else it }
        } catch (e: IOException) {
            if (cancel.isCancelled) {
                InstallOutcome.Failed(AdbFailure.CANCELLED, "Cancelled.")
            } else {
                val timeout = e.message?.contains("stall") == true
                InstallOutcome.Failed(
                    if (timeout) AdbFailure.TIMEOUT else AdbFailure.CONNECTION_LOST,
                    "The installation failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        } finally {
            client.close()
        }
    }

    internal fun looksLikeApk(apk: ByteArray): Boolean =
        apk.size >= 4 && apk[0] == 'P'.code.toByte() && apk[1] == 'K'.code.toByte() && apk[2] == 3.toByte() && apk[3] == 4.toByte()

    /** The stream destination for a streaming install of [size] bytes, given the watch's [features]. */
    internal fun installDestination(features: Set<String>, size: Int): String = when {
        "abb_exec" in features -> "abb_exec:package\u0000install\u0000-r\u0000-t\u0000-g\u0000-S\u0000$size"
        else -> "exec:cmd package install -r -t -g -S $size"
    }

    /** "Success" / "Failure [CODE]" parsing of pm's report (internal for the unit tests). */
    internal fun parseInstallReport(report: String): InstallOutcome = when {
        report.contains("Success") -> InstallOutcome.Success(report)
        report.contains("Failure") || report.contains("Error:") || report.contains("Exception") -> failureOf(report)
        report.isEmpty() -> InstallOutcome.Failed(AdbFailure.NO_RESULT, "The watch did not report an installation result.")
        else -> InstallOutcome.Failed(AdbFailure.REFUSED, "Unexpected installation output from the watch: $report")
    }

    private fun failureOf(report: String): InstallOutcome.Failed {
        val open = report.indexOf('[')
        val close = report.indexOf(']', open + 1)
        val code = if (open >= 0 && close > open) report.substring(open + 1, close) else report.trim()
        val reason = when {
            "UPDATE_INCOMPATIBLE" in code || "SHARED_USER_INCOMPATIBLE" in code -> AdbFailure.UPDATE_INCOMPATIBLE
            "VERSION_DOWNGRADE" in code || "DOWNGRADE" in code -> AdbFailure.VERSION_DOWNGRADE
            "INSUFFICIENT_STORAGE" in code || "MEDIA_UNAVAILABLE" in code -> AdbFailure.INSUFFICIENT_STORAGE
            "OLDER_SDK" in code -> AdbFailure.OLDER_SDK
            "INVALID_APK" in code || "PARSE_FAILED" in code || "NO_CERTIFICATES" in code || "BAD_" in code -> AdbFailure.INVALID_PACKAGE
            else -> AdbFailure.REFUSED
        }
        return InstallOutcome.Failed(reason, "The watch refused the installation ($code).")
    }
}
