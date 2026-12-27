package app.fieldtick.sessions.ui

import app.fieldtick.signal.spectrum.Chain
import app.fieldtick.signal.spectrum.MainChain
import android.content.res.Resources
import app.fieldtick.brother.BrotherError
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherMedia
import app.fieldtick.brother.LinkKind
import app.fieldtick.brother.LoadedMedia
import app.fieldtick.brother.MediaKind
import app.fieldtick.brother.PermissionKind
import app.fieldtick.sessions.R

/** Localised wording for Brother printing: stock names, printer errors, failures. Shared with the Printers screen. */
object BrotherTexts {
    fun mediaTitle(res: Resources, m: BrotherMedia): String = when (m.kind) {
        MediaKind.CONTINUOUS -> res.getString(R.string.st_br_media_cont, m.widthMm)
        MediaKind.DIE_CUT -> res.getString(R.string.st_br_media_die, m.widthMm, m.lengthMm)
        MediaKind.DIE_CUT_ROUND -> res.getString(R.string.st_br_media_round, m.widthMm)
        MediaKind.TZE_TAPE -> res.getString(R.string.st_br_media_tze, m.id.removePrefix("pt-tze"))
        MediaKind.HSE_TUBE -> res.getString(R.string.st_br_media_hse, m.id.removePrefix("pt-hse"))
    }

    fun loadedTitle(res: Resources, l: LoadedMedia): String = when (l) {
        LoadedMedia.None -> res.getString(R.string.st_br_ready_none)
        is LoadedMedia.Known -> res.getString(R.string.st_br_ready_loaded, mediaTitle(res, l.media))
        is LoadedMedia.Unknown -> res.getString(R.string.st_br_ready_unsupported, l.widthMm)
    }

    fun errorText(res: Resources, e: BrotherError): String = res.getString(
        when (e) {
            BrotherError.COVER_OPEN -> R.string.st_br_err_cover_open
            BrotherError.NO_MEDIA -> R.string.st_br_err_no_media
            BrotherError.END_OF_MEDIA -> R.string.st_br_err_end_of_media
            BrotherError.CUTTER_JAM -> R.string.st_br_err_cutter_jam
            BrotherError.WEAK_BATTERY -> R.string.st_br_err_weak_battery
            BrotherError.PRINTER_IN_USE -> R.string.st_br_err_in_use
            BrotherError.WRONG_MEDIA -> R.string.st_br_err_wrong_media
            BrotherError.BUFFER_FULL -> R.string.st_br_err_buffer_full
            BrotherError.COMMUNICATION -> R.string.st_br_err_communication
            BrotherError.OVERHEATING -> R.string.st_br_err_overheating
            BrotherError.BLACK_MARK_NOT_FOUND -> R.string.st_br_err_black_mark
            BrotherError.INCOMPATIBLE_MEDIA -> R.string.st_br_err_incompatible
            BrotherError.MEDIA_CANNOT_BE_FED -> R.string.st_br_err_cannot_feed
            BrotherError.PRINTER_TURNED_OFF, BrotherError.SYSTEM_ERROR -> R.string.st_br_err_generic
        },
    )

    /** The most useful message for a failure; [link] picks the Wi-Fi or Bluetooth wording of "can't reach it". */
    fun failureText(res: Resources, f: BrotherFailure, link: LinkKind?): String = when (f) {
        is BrotherFailure.PrinterReported -> {
            // The order of the enum is roughly "what to fix first".
            val first = f.errors.minByOrNull { it.ordinal }
            if (first == null) res.getString(R.string.st_br_err_generic) else errorText(res, first)
        }
        is BrotherFailure.WrongMedia -> {
            val needed = mediaTitle(res, f.needed)
            when (val l = f.loaded) {
                is LoadedMedia.Known -> res.getString(R.string.st_br_err_wrong_roll, mediaTitle(res, l.media), needed)
                is LoadedMedia.Unknown -> res.getString(R.string.st_br_err_wrong_roll_unknown, l.widthMm, needed)
                LoadedMedia.None -> errorText(res, BrotherError.NO_MEDIA)
            }
        }
        is BrotherFailure.InvalidJob -> res.getString(R.string.st_br_err_invalid)
        is BrotherFailure.PermissionDenied -> res.getString(
            if (f.kind == PermissionKind.LOCAL_NETWORK) R.string.st_br_err_perm_network else R.string.st_br_err_perm_bluetooth,
        )
        is BrotherFailure.Unreachable -> res.getString(if (link == LinkKind.BLUETOOTH_SPP) R.string.st_br_err_unreachable_bt else R.string.st_br_err_unreachable_wifi)
        is BrotherFailure.TimedOut -> res.getString(R.string.st_br_err_timeout)
        is BrotherFailure.Disconnected -> res.getString(R.string.st_br_err_disconnected)
        BrotherFailure.NoStatus -> res.getString(R.string.st_br_err_no_status)
        BrotherFailure.BluetoothOff -> res.getString(R.string.st_br_err_bluetooth_off)
        BrotherFailure.NotPaired -> res.getString(R.string.st_br_err_not_paired)
    }

    /** One line for what is known about a printer: errors, what is loaded, or why it cannot be reached. */
    fun readinessText(res: Resources, r: app.fieldtick.sessions.model.PrinterReadiness, link: LinkKind?): String = when (r) {
        app.fieldtick.sessions.model.PrinterReadiness.Unknown, app.fieldtick.sessions.model.PrinterReadiness.Checking -> res.getString(R.string.st_br_ready_checking)
        is app.fieldtick.sessions.model.PrinterReadiness.Ready -> when {
            r.errors.isNotEmpty() -> errorText(res, r.errors.minBy { it.ordinal })
            r.loaded != null -> res.getString(R.string.st_br_ready_loaded, mediaTitle(res, r.loaded!!))
            r.loadedWidthMm > 0 -> res.getString(R.string.st_br_ready_unsupported, r.loadedWidthMm)
            else -> res.getString(R.string.st_br_ready_none)
        }
        app.fieldtick.sessions.model.PrinterReadiness.NoStatus -> res.getString(R.string.st_br_ready_nostatus)
        is app.fieldtick.sessions.model.PrinterReadiness.Unreachable -> failureText(res, r.failure, link)
    }

    /** "U-238 series (indicative)" for a stored `SourceHint` name; null when the hint says nothing. */
    fun chainText(res: Resources, hint: String?, confidence: String? = null): String? =
        chainText(res, MainChain.fromStored(hint, confidence))

    /** The same for an analysed chain ([MainChain]): the series name, "(indicative)"; U-238 together with Th-232 reads as one. */
    fun chainText(res: Resources, chain: MainChain?): String? {
        chain ?: return null
        return res.getString(R.string.st_br_chain_fmt, chainName(res, chain))
    }

    /** "U-238 series", "Th-232 series", "U-238 and Th-232 series", "K-40", "Co-60" … (nuclide names are the same in every language). */
    fun chainName(res: Resources, chain: MainChain): String {
        val both = setOf(chain.chain) + chain.alsoPresent
        val resId = when {
            Chain.U238 in both && Chain.TH232 in both && chain.chain in setOf(Chain.U238, Chain.TH232) -> R.string.st_br_chain_uth
            chain.chain == Chain.U238 -> R.string.st_br_chain_u
            chain.chain == Chain.TH232 -> R.string.st_br_chain_th
            chain.chain == Chain.K40 -> R.string.st_br_chain_k
            chain.chain == Chain.CS137 -> R.string.st_br_chain_cs
            else -> return chain.chain.label
        }
        return res.getString(resId)
    }
}
