package app.fieldtick.brother

import java.io.ByteArrayOutputStream
import java.io.IOException

/** Timing knobs; the defaults suit a printer on the same Wi-Fi or a paired Bluetooth printer. */
data class ClientTimeouts(
    val statusMs: Int = 3_000,
    /** Time the printer gets, after the last byte, to report "printing completed". Cutting a 1 m label takes a while. */
    val completionMs: Int = 45_000,
    val pollMs: Int = 250,
)

/** Result of a successful send. [confirmed] is false when the printer never reported completion (no status over the link). */
data class PrintResult(val confirmed: Boolean, val finalStatus: PrinterStatus?, val statusBefore: PrinterStatus?)

/**
 * Runs print jobs and status queries over [open] (one fresh link per operation). Blocking: call from a worker thread.
 * [requireStatus] = true makes a missing status reply a failure ([BrotherFailure.NoStatus]); Wi-Fi printers that stay
 * silent on port 9100 are therefore handled with `false`, after which the job is sent unconfirmed.
 */
class BrotherPrinterClient(
    private val model: BrotherModel,
    private val open: () -> PrinterLink,
    private val timeouts: ClientTimeouts = ClientTimeouts(),
    private val requireStatus: Boolean = false,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Opens a link, asks for the status and closes again. Null = the printer did not answer. Throws [BrotherException]. */
    fun queryStatus(): PrinterStatus? = withLink { link -> readStatus(link, sendReset = true) }

    /**
     * Prints [pages] on [media]. Checks the printer first (errors, loaded stock vs [media]) so nothing is sent to a printer
     * that would reject or misprint it, then sends the job and waits for the completion status.
     */
    fun print(media: BrotherMedia, pages: List<RasterPage>, options: PrintOptions = PrintOptions(), checkMedia: Boolean = true): PrintResult {
        val job = try {
            RasterEncoder.buildJob(model, media, pages, options)
        } catch (e: RasterException) {
            throw BrotherException(BrotherFailure.InvalidJob(e.message ?: "invalid job"), e)
        }
        return withLink { link ->
            val before = readStatus(link, sendReset = true)
            if (before == null && requireStatus) throw BrotherException(BrotherFailure.NoStatus)
            if (before != null) preflight(before, media, checkMedia)
            try {
                link.write(job)
            } catch (e: IOException) {
                throw BrotherException(BrotherFailure.Disconnected(e.message), e)
            }
            awaitCompletion(link, before, expectStatus = before != null)
        }
    }

    private fun preflight(status: PrinterStatus, media: BrotherMedia, checkMedia: Boolean) {
        val blocking = status.errors - BrotherError.WEAK_BATTERY - BrotherError.PRINTER_IN_USE
        if (blocking.isNotEmpty()) throw BrotherException(BrotherFailure.PrinterReported(blocking, status))
        if (status.errors.contains(BrotherError.PRINTER_IN_USE)) throw BrotherException(BrotherFailure.PrinterReported(setOf(BrotherError.PRINTER_IN_USE), status))
        if (!checkMedia) return
        val loaded = status.loadedMedia(model)
        if (loaded is LoadedMedia.None) throw BrotherException(BrotherFailure.PrinterReported(setOf(BrotherError.NO_MEDIA), status))
        if (!MediaDetector.matches(loaded, media)) throw BrotherException(BrotherFailure.WrongMedia(loaded, media))
    }

    private fun readStatus(link: PrinterLink, sendReset: Boolean): PrinterStatus? {
        try {
            if (sendReset) link.write(RasterEncoder.reset(model.family))
            link.write(RasterEncoder.statusRequest())
        } catch (e: IOException) {
            throw BrotherException(BrotherFailure.Disconnected(e.message), e)
        }
        return readFrame(link, timeouts.statusMs, stopOnError = false) { it.statusType == StatusType.REPLY }
    }

    private fun awaitCompletion(link: PrinterLink, before: PrinterStatus?, expectStatus: Boolean): PrintResult {
        if (!expectStatus) {
            // No status channel proven: give a silent printer a moment to take the data, then report "sent".
            val s = readFrame(link, 1_500, stopOnError = true) { it.statusType == StatusType.PRINTING_COMPLETED }
            return PrintResult(confirmed = s != null && s.statusType == StatusType.PRINTING_COMPLETED, finalStatus = s, statusBefore = before)
        }
        val s = readFrame(link, timeouts.completionMs, stopOnError = true) { it.statusType == StatusType.PRINTING_COMPLETED }
        return when {
            s == null -> if (requireStatus) throw BrotherException(BrotherFailure.TimedOut("completion")) else PrintResult(false, null, before)
            s.statusType == StatusType.PRINTING_COMPLETED -> PrintResult(true, s, before)
            else -> throw BrotherException(BrotherFailure.PrinterReported(s.errors.ifEmpty { setOf(BrotherError.SYSTEM_ERROR) }, s))
        }
    }

    /**
     * Reads frames until [accept] says so, an error frame arrives ([stopOnError]) or [totalMs] ran out. Returns the
     * accepted or error frame, null on timeout.
     */
    private fun readFrame(link: PrinterLink, totalMs: Int, stopOnError: Boolean, accept: (PrinterStatus) -> Boolean): PrinterStatus? {
        val buf = ByteArrayOutputStream()
        val deadline = nowMs() + totalMs
        var scanned = 0
        while (true) {
            val remaining = (deadline - nowMs()).toInt()
            if (remaining <= 0) return null
            val chunk = try {
                link.read(256, minOf(timeouts.pollMs, remaining))
            } catch (e: IOException) {
                throw BrotherException(BrotherFailure.Disconnected(e.message), e)
            }
            if (chunk.isNotEmpty()) buf.write(chunk)
            val all = buf.toByteArray()
            while (true) {
                val (st, next) = PrinterStatus.findIn(all, scanned) ?: break
                scanned = next
                if (stopOnError && (st.statusType == StatusType.ERROR || (st.hasErrors && st.statusType != StatusType.REPLY))) return st
                if (accept(st)) return st
            }
        }
    }

    private fun <T> withLink(block: (PrinterLink) -> T): T {
        val link = try {
            open()
        } catch (e: BrotherException) {
            throw e
        } catch (e: IOException) {
            throw BrotherException(BrotherFailure.Unreachable(e.message), e)
        }
        try {
            return block(link)
        } finally {
            link.close()
        }
    }
}
