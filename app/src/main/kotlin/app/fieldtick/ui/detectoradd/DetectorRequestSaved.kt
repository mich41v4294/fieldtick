package app.fieldtick.ui.detectoradd

import android.content.Context
import app.fieldtick.capture.CaptureStash
import app.fieldtick.capture.CaptureTransport
import app.fieldtick.capture.StashedCapture
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A capture the user chose to send later, as the "Saved requests" list shows it. Storage, the 30-day retention and the
 * reminder five days before deletion are all owned by [CaptureStash] (core:capture); this is only a display view of a
 * [StashedCapture]. It holds no identifier: the ZIP is already redacted and these are display facts.
 */
data class SavedRequest(
    val id: String,
    val model: String,
    val firmware: String = "",
    /** One of GitHubIssues.DETECTOR_TRANSPORT_OPTIONS, or blank. */
    val transportOption: String = "",
    val capabilities: String = "",
    val zipName: String,
    val expiresAtMs: Long,
    val file: File,
)

object SavedRequests {
    private const val DIR = "capture-stash"
    private const val FIRMWARE = "firmware"
    private const val TRANSPORT_OPTION = "transportOption"
    private const val CAPABILITIES = "capabilities"
    private const val ZIP_NAME = "zipName"

    /** The one stash for "Save for later" (private app storage; nothing leaves the device). */
    fun stash(context: Context): CaptureStash = CaptureStash(File(context.filesDir, DIR))

    fun facts(firmware: String, transportOption: String, capabilities: String, zipName: String): Map<String, String> = buildMap {
        if (firmware.isNotBlank()) put(FIRMWARE, firmware)
        if (transportOption.isNotBlank()) put(TRANSPORT_OPTION, transportOption)
        if (capabilities.isNotBlank()) put(CAPABILITIES, capabilities)
        put(ZIP_NAME, zipName)
    }

    fun of(c: StashedCapture): SavedRequest = SavedRequest(
        id = c.id,
        model = c.title,
        firmware = c.facts[FIRMWARE].orEmpty(),
        transportOption = c.facts[TRANSPORT_OPTION].orEmpty(),
        capabilities = c.facts[CAPABILITIES].orEmpty(),
        zipName = c.facts[ZIP_NAME] ?: "${c.id}.zip",
        expiresAtMs = c.expiresAtMs,
        file = c.file,
    )

    /** Whole days left, never negative, rounded up so "expires today" reads 1 until it is gone. */
    fun daysLeft(r: SavedRequest, nowMs: Long): Int =
        maxOf(0L, TimeUnit.MILLISECONDS.toDays(r.expiresAtMs - nowMs + TimeUnit.DAYS.toMillis(1) - 1)).toInt()

    fun transportOf(kind: app.fieldtick.model.TransportKind?): CaptureTransport = when (kind) {
        app.fieldtick.model.TransportKind.SPP -> CaptureTransport.CLASSIC_BT
        app.fieldtick.model.TransportKind.USB -> CaptureTransport.USB
        app.fieldtick.model.TransportKind.LAN -> CaptureTransport.LAN
        else -> CaptureTransport.BLE
    }
}
