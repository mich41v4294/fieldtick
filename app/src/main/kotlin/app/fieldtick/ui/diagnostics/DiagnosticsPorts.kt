package app.fieldtick.ui.diagnostics

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.fieldtick.FieldTickApp
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.settings.CaptureFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import app.fieldtick.model.FileStamp
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** App-shell preferences, as a small interface (tests use an in-memory one). */
interface UiPrefsAccess {
    val prefs: Flow<UiPrefs>
    suspend fun update(transform: (UiPrefs) -> UiPrefs)
}

fun UiPrefsStore.access(): UiPrefsAccess = object : UiPrefsAccess {
    override val prefs: Flow<UiPrefs> get() = this@access.prefs
    override suspend fun update(transform: (UiPrefs) -> UiPrefs) = this@access.update(transform)
}

/** Raw captures and the bug-report ZIP. Every call does its own IO off the main thread. */
interface DiagnosticsFiles {
    suspend fun listCaptures(): List<CaptureFile>
    suspend fun delete(name: String): Boolean

    /** content:// Uri of a capture (FileProvider), for sharing. */
    suspend fun shareUri(name: String): Uri

    /** Copies a capture to a SAF document. */
    suspend fun copyTo(name: String, target: Uri)

    /** The settings as JSON (settings repository snapshot). */
    suspend fun settingsSnapshot(): String

    /** App, phone and OS details for the bundle. */
    fun appInfo(): String

    /** Bluetooth lines Android logged inside this app's process ([BluetoothAppLog]); "" when unavailable. */
    suspend fun bluetoothLog(): String = ""

    /** Redacts personal data from bundle texts and capture names (salt random per install). */
    fun redactor(): DebugRedactor

    /**
     * Writes a ZIP of [texts] (entry name → content) plus, when explicitly requested, the [captureCount]
     * newest captures (≤ [MAX_CAPTURE_BYTES] in total) to the shareable exports folder; returns its content
     * Uri. Raw captures are opt-in because their contents have not necessarily passed through the redactor.
     */
    suspend fun writeBundle(texts: Map<String, String>, captureCount: Int = 0): Uri

    companion object {
        const val MAX_CAPTURE_BYTES = 20L * 1024 * 1024

        /** Only plain file names from the capture listing (no paths). */
        fun isSafeName(name: String): Boolean =
            name.isNotBlank() && !name.contains('/') && !name.contains('\\') && name != "." && name != ".."
    }
}

class AppDiagnosticsFiles(private val app: FieldTickApp) : DiagnosticsFiles {
    private val dir: File? get() = app.graph.session.capturesDir

    private fun file(name: String): File {
        require(DiagnosticsFiles.isSafeName(name)) { "bad capture name" }
        val d = dir ?: throw IllegalStateException("no captures folder")
        return File(d, name)
    }

    override suspend fun listCaptures(): List<CaptureFile> = withContext(Dispatchers.IO) {
        (dir?.listFiles()?.toList() ?: emptyList())
            .filter { it.isFile }
            .sortedByDescending { it.lastModified() }
            .map { CaptureFile(it.name, it.length(), it.lastModified()) }
    }

    override suspend fun delete(name: String): Boolean = withContext(Dispatchers.IO) { file(name).delete() }

    override suspend fun shareUri(name: String): Uri = withContext(Dispatchers.IO) {
        val f = file(name)
        check(f.isFile) { "capture not found" }
        app.graph.dataAsync().files.uriFor(f)
    }

    override suspend fun copyTo(name: String, target: Uri) = withContext(Dispatchers.IO) {
        val f = file(name)
        val out = app.contentResolver.openOutputStream(target, "wt") ?: throw IllegalStateException("cannot write the document")
        out.use { o -> f.inputStream().use { it.copyTo(o) } }
        Unit
    }

    override suspend fun settingsSnapshot(): String = app.graph.dataAsync().settings.exportSnapshot()

    @Volatile private var cachedRedactor: DebugRedactor? = null

    /** Salt kept in noBackupFilesDir: never in backups or device transfers, so hashes can't be matched elsewhere. */
    override fun redactor(): DebugRedactor = cachedRedactor ?: synchronized(this) {
        cachedRedactor ?: DebugRedactor(redactionSalt(File(app.noBackupFilesDir, "diag_salt"))).also { cachedRedactor = it }
    }

    // Runs `logcat` (blocking, bounded by BluetoothAppLog.TIMEOUT_S): never on the main thread.
    override suspend fun bluetoothLog(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { BluetoothAppLog.read() }

    override fun appInfo(): String = buildString {
        val pm = app.packageManager
        val pi = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getPackageInfo(app.packageName, 0)
        }.getOrNull()
        appendLine("app=${app.packageName} version=${pi?.versionName} (${pi?.longVersionCode})")
        appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} build=${Build.DISPLAY}")
        appendLine("locale=${Locale.getDefault().toLanguageTag()}")
        appendLine("time=${Date()}")
    }

    override suspend fun writeBundle(texts: Map<String, String>, captureCount: Int): Uri = withContext(Dispatchers.IO) {
        val data = app.graph.dataAsync()
        val stamp = FileStamp.of(System.currentTimeMillis(), zone = ZoneId.systemDefault())
        val zip = data.files.newExportFile("fieldtick-bug-report-$stamp.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            for ((name, text) in texts) {
                z.putNextEntry(ZipEntry(name))
                // Redact again at the archive boundary so a future caller cannot accidentally add PII.
                z.write(redactor().text(text).toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            var budget = DiagnosticsFiles.MAX_CAPTURE_BYTES
            val captures = (dir?.listFiles()?.toList() ?: emptyList()).filter { it.isFile }.sortedByDescending { it.lastModified() }
            for (f in captures.take(captureCount.coerceAtLeast(0))) {
                if (f.length() > budget) continue
                budget -= f.length()
                // Capture names and contents can both carry detector identifiers. Redact the payload as
                // well as the name when a caller explicitly opts into including a capture.
                z.putNextEntry(ZipEntry("captures/" + redactor().text(f.name)))
                val content = f.inputStream().use { it.readBytes() }
                z.write(redactor().text(content.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        data.files.uriFor(zip)
    }
}

/** Reads (or creates) a random per-install salt for [DebugRedactor]. Falls back to a process-random salt. */
internal fun redactionSalt(file: File): String = runCatching {
    if (file.isFile) file.readText().trim().takeIf { it.length >= 16 }?.let { return@runCatching it }
    val salt = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID().toString()
    file.parentFile?.mkdirs()
    file.writeText(salt)
    salt
}.getOrElse { java.util.UUID.randomUUID().toString() }
