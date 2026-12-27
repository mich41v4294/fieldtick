package app.fieldtick.brother

/** Things a printer can complain about in its status reply (names follow the references' error tables). */
enum class BrotherError {
    NO_MEDIA,
    END_OF_MEDIA,
    CUTTER_JAM,
    WEAK_BATTERY,
    PRINTER_IN_USE,
    PRINTER_TURNED_OFF,

    /** "Replace media" / wrong media: the loaded stock does not match the print information. */
    WRONG_MEDIA,
    BUFFER_FULL,
    COMMUNICATION,
    COVER_OPEN,
    OVERHEATING,
    BLACK_MARK_NOT_FOUND,
    MEDIA_CANNOT_BE_FED,
    SYSTEM_ERROR,
    INCOMPATIBLE_MEDIA,
}

enum class StatusType(val code: Int) {
    REPLY(0x00), PRINTING_COMPLETED(0x01), ERROR(0x02), EXIT_IF_MODE(0x03), TURNED_OFF(0x04), NOTIFICATION(0x05), PHASE_CHANGE(0x06), UNKNOWN(-1);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** Parsed 32-byte status reply (`ESC i S` answer or an unsolicited notification). */
class PrinterStatus private constructor(val raw: ByteArray) {
    private fun u(i: Int) = raw[i].toInt() and 0xFF

    val seriesCode: Int get() = u(3)
    val modelCode: Int get() = u(4)

    /** QL replies carry series code '4' (0x34); every other series is treated as PT. */
    val isQl: Boolean get() = seriesCode == 0x34

    val model: BrotherModel? get() = BrotherModel.fromStatusCodes(seriesCode, modelCode)

    val errorInfo1: Int get() = u(8)
    val errorInfo2: Int get() = u(9)
    val mediaWidthMm: Int get() = u(10)
    val mediaTypeCode: Int get() = u(11)
    val mediaLengthMm: Int get() = u(17)
    val statusType: StatusType get() = StatusType.of(u(18))
    val phaseType: Int get() = u(19)
    val phaseNumber: Int get() = (u(20) shl 8) or u(21)

    /** 0 none, 1 cover open, 2 cover closed, 3 cooling started, 4 cooling finished (PT); QL knows only 3 and 4. */
    val notification: Int get() = u(22)

    /** PT only: raw battery byte (see [batteryPercent]) and tape / text colour ids. */
    val batteryCode: Int get() = if (isQl) 0 else u(6)
    val tapeColorId: Int get() = if (isQl) 0 else u(24)
    val textColorId: Int get() = if (isQl) 0 else u(25)
    val extendedError: Int get() = if (isQl) 0 else u(7)

    /** Rough battery level from the PT status byte; null when the printer reports none or runs on AC. */
    val batteryPercent: Int?
        get() = when (batteryCode) {
            0x00, 0x20, 0x30 -> 100
            0x01, 0x22, 0x32 -> 60
            0x02, 0x23, 0x33 -> 25
            0x03, 0x24, 0x34 -> 5
            else -> null
        }

    val errors: Set<BrotherError>
        get() = buildSet {
            val e1 = errorInfo1
            val e2 = errorInfo2
            if (e1 and 0x01 != 0) add(BrotherError.NO_MEDIA)
            if (e1 and 0x02 != 0) add(BrotherError.END_OF_MEDIA)
            if (e1 and 0x04 != 0) add(BrotherError.CUTTER_JAM)
            if (isQl) {
                if (e1 and 0x10 != 0) add(BrotherError.PRINTER_IN_USE)
                if (e1 and 0x20 != 0 && statusType == StatusType.TURNED_OFF) add(BrotherError.PRINTER_TURNED_OFF)
                if (e2 and 0x40 != 0) add(BrotherError.MEDIA_CANNOT_BE_FED)
            } else {
                if (e1 and 0x08 != 0) add(BrotherError.WEAK_BATTERY)
                if (e2 and 0x08 != 0) add(BrotherError.BUFFER_FULL)
                if (e2 and 0x20 != 0) add(BrotherError.OVERHEATING)
                if (e2 and 0x40 != 0) add(BrotherError.BLACK_MARK_NOT_FOUND)
                if (extendedError == 0x21 || mediaTypeCode == 0xFF) add(BrotherError.INCOMPATIBLE_MEDIA)
            }
            if (e2 and 0x01 != 0) add(BrotherError.WRONG_MEDIA)
            if (e2 and 0x02 != 0) add(BrotherError.BUFFER_FULL)
            if (e2 and 0x04 != 0) add(BrotherError.COMMUNICATION)
            if (e2 and 0x10 != 0) add(BrotherError.COVER_OPEN)
            if (e2 and 0x80 != 0) add(BrotherError.SYSTEM_ERROR)
            // A cover-open notification arrives with its own status type and no error bits on some PT models.
            if (!isQl && statusType == StatusType.NOTIFICATION && notification == 0x01) add(BrotherError.COVER_OPEN)
        }

    val hasErrors: Boolean get() = errors.any { it != BrotherError.WEAK_BATTERY }

    /** What the printer says is loaded, mapped through [BrotherMedias] for [model] (null when unknown). */
    fun loadedMedia(model: BrotherModel): LoadedMedia = MediaDetector.detect(model, this)

    override fun toString() = "PrinterStatus(model=0x${modelCode.toString(16)}, type=$statusType, errors=$errors, media=${mediaWidthMm}x$mediaLengthMm/0x${mediaTypeCode.toString(16)})"

    companion object {
        const val SIZE = 32

        /** Parses a status frame; null when it is not 32 bytes starting with the print-head mark 0x80, 0x20. */
        fun parse(bytes: ByteArray): PrinterStatus? {
            if (bytes.size != SIZE) return null
            if ((bytes[0].toInt() and 0xFF) != 0x80 || bytes[1].toInt() != 0x20) return null
            return PrinterStatus(bytes.copyOf())
        }

        /** Finds the first valid status frame in [bytes] (a buffered stream may hold other bytes in front); null if none. */
        fun findIn(bytes: ByteArray, from: Int = 0): Pair<PrinterStatus, Int>? {
            var i = from
            while (i + SIZE <= bytes.size) {
                if ((bytes[i].toInt() and 0xFF) == 0x80 && bytes[i + 1].toInt() == 0x20) {
                    parse(bytes.copyOfRange(i, i + SIZE))?.let { return it to (i + SIZE) }
                }
                i++
            }
            return null
        }
    }
}

/** What the loaded stock is, from the printer's point of view. */
sealed interface LoadedMedia {
    /** Nothing loaded (or the cover is open and nothing is reported). */
    data object None : LoadedMedia

    /** A stock FieldTick has a layout for. */
    data class Known(val media: BrotherMedia) : LoadedMedia

    /** Something is loaded that FieldTick cannot lay out for on this model (width/length in mm as reported). */
    data class Unknown(val widthMm: Int, val lengthMm: Int, val typeCode: Int) : LoadedMedia
}

object MediaDetector {
    fun detect(model: BrotherModel, s: PrinterStatus): LoadedMedia {
        val w = s.mediaWidthMm
        val l = s.mediaLengthMm
        val t = s.mediaTypeCode
        if (t == 0x00 || w == 0) return LoadedMedia.None
        val candidates = BrotherMedias.forModel(model)
        val found: BrotherMedia? = if (model.family.isQl) {
            when (t) {
                0x4A -> candidates.firstOrNull { it.kind == MediaKind.CONTINUOUS && it.widthMm == w }
                0x4B -> candidates.firstOrNull { it.kind.isFixedLength && it.widthMm == w && it.lengthMm == l }
                else -> null
            }
        } else {
            when (t) {
                0x11 -> candidates.firstOrNull { it.kind == MediaKind.HSE_TUBE && it.widthMm == w }
                0xFF -> null
                else -> candidates.firstOrNull { it.kind == MediaKind.TZE_TAPE && it.widthMm == w && t in it.ptStatusTypes }
                    ?: candidates.firstOrNull { it.kind == MediaKind.TZE_TAPE && it.widthMm == w && t != 0x13 && t != 0x17 }
            }
        }
        return if (found != null) LoadedMedia.Known(found) else LoadedMedia.Unknown(w, l, t)
    }

    /** True when what is loaded is the stock [wanted] describes. */
    fun matches(loaded: LoadedMedia, wanted: BrotherMedia): Boolean = loaded is LoadedMedia.Known && loaded.media == wanted
}
