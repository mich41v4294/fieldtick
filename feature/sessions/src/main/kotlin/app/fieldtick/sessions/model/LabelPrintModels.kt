package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherMedia
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.qr.label.LabelContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What FieldTick last learned about the stock in a configured printer. */
sealed interface PrinterReadiness {
    /** Not asked yet (or the sheet has just opened). */
    data object Unknown : PrinterReadiness

    data object Checking : PrinterReadiness

    /** The printer answered: [loaded] is what it reports (null = nothing / unknown stock), [errors] its error flags. */
    data class Ready(val loaded: BrotherMedia?, val loadedWidthMm: Int, val errors: Set<app.fieldtick.brother.BrotherError>, val batteryPercent: Int?) : PrinterReadiness

    /** The printer is configured but cannot be reached right now. */
    data class Unreachable(val failure: BrotherFailure) : PrinterReadiness

    /** Reached, but it does not report status over this link (some Wi-Fi printers); printing still works, unconfirmed. */
    data object NoStatus : PrinterReadiness
}

/** A configured Brother printer as the label sheet and the Printers screen see it. */
@Immutable
data class BrotherPrinterUi(
    val id: String,
    val name: String,
    val model: BrotherModel,
    val link: LinkKind,
    /** Where it is reached: host:port or the Bluetooth device name (never printed in logs). */
    val address: String,
    /** The user's default stock for this printer (media id), or null = whatever is loaded. */
    val defaultMediaId: String?,
    val readiness: PrinterReadiness = PrinterReadiness.Unknown,
    val rotate180: Boolean = false,
    val isDefault: Boolean = false,
)

/** State of a batch print. */
sealed interface BrotherJobUi {
    data object Idle : BrotherJobUi

    data class Running(val printerName: String, val done: Int, val total: Int, val currentName: String) : BrotherJobUi

    /**
     * Stopped at label [done] + 1 of [total]. [suggestedMedia] is set for a wrong-roll failure when the loaded stock is
     * one this printer can print on, so the sheet can offer "use that layout".
     */
    data class Failed(
        val printerName: String,
        val done: Int,
        val total: Int,
        val failedName: String,
        val failure: BrotherFailure,
        val suggestedMedia: BrotherMedia?,
    ) : BrotherJobUi

    /** All sent. [unconfirmed] labels were sent to a printer that does not report completion. */
    data class Finished(val printerName: String, val total: Int, val unconfirmed: Boolean) : BrotherJobUi
}

/**
 * What the label sheet needs from the app to print on Brother printers and to remember its choices. Provided through
 * [app.fieldtick.sessions.ui.LocalLabelPrint]; null in previews and tests (the sheet then offers only the PDF paths).
 */
interface LabelPrintPort {
    val printers: StateFlow<List<BrotherPrinterUi>>
    val job: StateFlow<BrotherJobUi>

    /** Bit mask of [app.fieldtick.qr.label.LabelFields] remembered from the last print. */
    val fieldsMask: StateFlow<Int>
    fun setFieldsMask(mask: Int)

    /** Runtime permissions still to be granted before [printerId] can be used (local network, Bluetooth). */
    fun requiredPermissions(printerId: String): List<String>

    /** Asks the printer what is loaded; updates [printers]. */
    fun refreshStatus(printerId: String)

    /** Prints [labels] one by one on [mediaId] (a [BrotherMedia] id), cutting each; progress in [job]. */
    fun print(printerId: String, mediaId: String, labels: List<LabelContent>, options: BrotherBatchOptions = BrotherBatchOptions())

    /** After a failure: tries the failed label again, optionally on another stock ([mediaId]); continues with the rest. */
    fun resume(mediaId: String? = null)

    /** After a failure: leaves the failed label out and carries on with the next. */
    fun skipFailed()

    /** Stops the batch (the label being sent may still come out). */
    fun cancel()

    /** Forgets a finished or failed job. */
    fun clearJob()

    /** Opens Settings › Printers (add / pair a printer, test print). */
    fun openPrinters()
}

/** How a multi-label Brother job is sent and cut. */
data class BrotherBatchOptions(
    /** Several labels in one chain job (pages) per chunk instead of one job per label. */
    val chain: Boolean = true,
    /** Cut only at the end of the job instead of after every label. */
    val cutAtEndOnly: Boolean = false,
    /** PT only: half cut (the backing stays). */
    val halfCut: Boolean = false,
)

/** A port that offers nothing (no printers); handy default for hosts and previews. */
object NoLabelPrint : LabelPrintPort {
    override val printers: StateFlow<List<BrotherPrinterUi>> = MutableStateFlow(emptyList())
    override val job: StateFlow<BrotherJobUi> = MutableStateFlow(BrotherJobUi.Idle)
    override val fieldsMask: StateFlow<Int> = MutableStateFlow(app.fieldtick.qr.label.LabelFields.DEFAULT.toMask())
    override fun setFieldsMask(mask: Int) {}
    override fun requiredPermissions(printerId: String) = emptyList<String>()
    override fun refreshStatus(printerId: String) {}
    override fun print(printerId: String, mediaId: String, labels: List<LabelContent>, options: BrotherBatchOptions) {}
    override fun resume(mediaId: String?) {}
    override fun skipFailed() {}
    override fun cancel() {}
    override fun clearJob() {}
    override fun openPrinters() {}
}
