package app.fieldtick.wear

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import app.fieldtick.wearbridge.ApkTransfer
import app.fieldtick.wearbridge.WatchApkCheck
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/**
 * Reads the APK the user picked and runs the pre-flight checks shared by both install paths (Data
 * Layer and ADB): it is an APK, not absurdly large, and is FieldTick signed with the phone app's key.
 */
internal object WatchApkFile {
    /** Why the picked file cannot be installed on the watch. */
    class Rejected(val kind: Kind) : Exception(kind.name) {
        enum class Kind { READ_FAILED, NOT_AN_APK, TOO_LARGE, UNREADABLE, WRONG_PACKAGE, NOT_SIGNED, DIFFERENT_KEY }
    }

    /** Blocking (disk + signature parsing): call off the main thread. Throws [Rejected]. */
    fun load(context: Context, uri: Uri): ByteArray {
        val bytes = readBytes(context, uri)
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte() || bytes[2] != 3.toByte() || bytes[3] != 4.toByte()) {
            throw Rejected(Rejected.Kind.NOT_AN_APK)
        }
        rejectUnless(verify(context, bytes))
        return bytes
    }

    private fun rejectUnless(verdict: WatchApkCheck.Verdict) {
        when (verdict) {
            WatchApkCheck.Verdict.OK -> Unit
            WatchApkCheck.Verdict.UNREADABLE -> throw Rejected(Rejected.Kind.UNREADABLE)
            WatchApkCheck.Verdict.WRONG_PACKAGE -> throw Rejected(Rejected.Kind.WRONG_PACKAGE)
            WatchApkCheck.Verdict.NOT_SIGNED -> throw Rejected(Rejected.Kind.NOT_SIGNED)
            WatchApkCheck.Verdict.DIFFERENT_KEY -> throw Rejected(Rejected.Kind.DIFFERENT_KEY)
        }
    }

    private fun readBytes(context: Context, uri: Uri): ByteArray =
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream(ApkTransfer.CHUNK_SIZE)
                val buf = ByteArray(ApkTransfer.CHUNK_SIZE)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > ApkTransfer.MAX_APK_BYTES) throw Rejected(Rejected.Kind.TOO_LARGE)
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw Rejected(Rejected.Kind.READ_FAILED)
        } catch (e: Rejected) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the picked APK", e)
            throw Rejected(Rejected.Kind.READ_FAILED)
        }

    /** Parses the APK through the platform (a temp copy in the cache) and compares package + signers with the phone app. */
    private fun verify(context: Context, bytes: ByteArray): WatchApkCheck.Verdict {
        val pm = context.packageManager
        val temp = File(context.cacheDir, "watch-apk-check.apk")
        return try {
            temp.outputStream().use { it.write(bytes) }
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(temp.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION") pm.getPackageArchiveInfo(temp.path, flags)
            }
            val own = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, flags)
            }
            WatchApkCheck.verdict(context.packageName, archive?.packageName, signers(own.signingInfo), signers(archive?.signingInfo))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cannot inspect the picked APK", e)
            WatchApkCheck.Verdict.UNREADABLE
        } finally {
            runCatching { temp.delete() }
        }
    }

    private fun signers(info: android.content.pm.SigningInfo?): Set<String> {
        if (info == null) return emptySet()
        val certs = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        val digest = MessageDigest.getInstance("SHA-256")
        return certs.orEmpty().map { digest.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    private const val TAG = "FieldTick"
}
