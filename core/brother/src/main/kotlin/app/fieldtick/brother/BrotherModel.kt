package app.fieldtick.brother

/**
 * Protocol family: which raster command dialect a printer speaks and the geometry of its print head.
 *
 * Numbers come from Brother's published Raster Command References (see docs/printing/BROTHER.md for the document
 * list and versions): QL-800/810W/820NWB v1.01 (720 pins), QL-1100/1110NWB/1115NWB v1.00 (1296 pins),
 * PT-P900/P900W/P950NW/P910BT v1.02 (560 pins) and PT-E550W/PT-P750W v1.00 (128 pins).
 */
enum class RasterFamily(
    val dpi: Int,
    val headPins: Int,
    /** NUL bytes sent first to flush a half-received previous job (the references use 400 for QL, 200/100 for PT). */
    val invalidateBytes: Int,
    /** QL rows are `g 00 n data`; PT rows are `g nLo nHi data`. */
    val twoByteRowLength: Boolean,
    /** Shortest/longest continuous label in dots and the feed-margin range, in dots at [dpi]. */
    val minLengthDots: Int,
    val maxLengthDots: Int,
    val minMarginDots: Int,
    val maxMarginDots: Int,
) {
    QL_720(dpi = 300, headPins = 720, invalidateBytes = 400, twoByteRowLength = false, minLengthDots = 150, maxLengthDots = 11811, minMarginDots = 35, maxMarginDots = 1500),
    QL_1296(dpi = 300, headPins = 1296, invalidateBytes = 400, twoByteRowLength = false, minLengthDots = 301, maxLengthDots = 35434, minMarginDots = 35, maxMarginDots = 1500),
    PT_560(dpi = 360, headPins = 560, invalidateBytes = 200, twoByteRowLength = true, minLengthDots = 57, maxLengthDots = 14173, minMarginDots = 14, maxMarginDots = 1800),
    PT_128(dpi = 180, headPins = 128, invalidateBytes = 100, twoByteRowLength = true, minLengthDots = 31, maxLengthDots = 7086, minMarginDots = 14, maxMarginDots = 900);

    /** Bytes in one raster line (head pins / 8): 90, 162, 70 or 16. */
    val rowBytes: Int get() = headPins / 8

    val isQl: Boolean get() = !twoByteRowLength
    val isPt: Boolean get() = twoByteRowLength

    fun dotsToMm(dots: Int): Double = dots * 25.4 / dpi
    fun mmToDots(mm: Double): Int = Math.round(mm * dpi / 25.4).toInt()
}

/** How a printer is reached. */
enum class LinkKind { WIFI_TCP, BLUETOOTH_SPP }

/**
 * A supported printer model. [modelCode] / [seriesCode] are the bytes 4 and 3 of the 32-byte status reply; they are
 * only used to recognise the model, never to refuse a print (Brother's own tables disagree with each other for some
 * PT models).
 *
 * USB-only models (QL-800, QL-1100) and Bluetooth-LE-only "Cube" models (PT-P300BT) are not listed: FieldTick has no
 * USB print path and Brother publishes no protocol for the Cube line.
 */
enum class BrotherModel(
    val displayName: String,
    val family: RasterFamily,
    val seriesCode: Int,
    val modelCode: Int?,
    val wifi: Boolean,
    val bluetooth: Boolean,
    /** Wired LAN models also take raw TCP on port 9100; discovery treats them like Wi-Fi ones. */
    val ethernet: Boolean,
    /** TIFF/PackBits row compression (`M 02`). The QL-800 and, as far as published, the PT-128 models have none. */
    val compression: Boolean,
    val halfCut: Boolean,
    val twoColor: Boolean,
    /** True when Brother publishes a raster reference for exactly this model (PT-P710BT does not). */
    val documented: Boolean,
    /** Lower-case prefixes of the model's Bluetooth / mDNS names, used to pre-select the model. */
    val namePrefixes: List<String>,
) {
    QL_810W("QL-810W", RasterFamily.QL_720, 0x34, 0x39, wifi = true, bluetooth = false, ethernet = false, compression = true, halfCut = false, twoColor = true, documented = true, namePrefixes = listOf("ql-810w", "ql810w")),
    QL_820NWB("QL-820NWB", RasterFamily.QL_720, 0x34, 0x41, wifi = true, bluetooth = true, ethernet = true, compression = true, halfCut = false, twoColor = true, documented = true, namePrefixes = listOf("ql-820nwb", "ql820nwb")),
    QL_1110NWB("QL-1110NWB", RasterFamily.QL_1296, 0x34, 0x44, wifi = true, bluetooth = true, ethernet = true, compression = true, halfCut = false, twoColor = false, documented = true, namePrefixes = listOf("ql-1110nwb", "ql1110nwb")),
    QL_1115NWB("QL-1115NWB", RasterFamily.QL_1296, 0x34, 0x45, wifi = true, bluetooth = true, ethernet = true, compression = true, halfCut = false, twoColor = false, documented = true, namePrefixes = listOf("ql-1115nwb", "ql1115nwb")),
    PT_E550W("PT-E550W", RasterFamily.PT_128, 0x30, 0x66, wifi = true, bluetooth = false, ethernet = false, compression = false, halfCut = true, twoColor = false, documented = true, namePrefixes = listOf("pt-e550w", "pte550w")),
    PT_P750W("PT-P750W", RasterFamily.PT_128, 0x30, 0x68, wifi = true, bluetooth = false, ethernet = false, compression = false, halfCut = true, twoColor = false, documented = true, namePrefixes = listOf("pt-p750w", "ptp750w")),
    PT_P900W("PT-P900W", RasterFamily.PT_560, 0x30, 0x69, wifi = true, bluetooth = false, ethernet = false, compression = true, halfCut = true, twoColor = false, documented = true, namePrefixes = listOf("pt-p900w", "ptp900w")),
    PT_P950NW("PT-P950NW", RasterFamily.PT_560, 0x30, 0x70, wifi = true, bluetooth = false, ethernet = true, compression = true, halfCut = true, twoColor = false, documented = true, namePrefixes = listOf("pt-p950nw", "ptp950nw")),
    PT_P910BT("PT-P910BT", RasterFamily.PT_560, 0x30, 0x78, wifi = false, bluetooth = true, ethernet = false, compression = true, halfCut = true, twoColor = false, documented = true, namePrefixes = listOf("pt-p910bt", "ptp910bt")),
    PT_P710BT("PT-P710BT", RasterFamily.PT_128, 0x30, null, wifi = false, bluetooth = true, ethernet = false, compression = false, halfCut = true, twoColor = false, documented = false, namePrefixes = listOf("pt-p710bt", "ptp710bt"));

    val transports: Set<LinkKind>
        get() = buildSet {
            if (wifi || ethernet) add(LinkKind.WIFI_TCP)
            if (bluetooth) add(LinkKind.BLUETOOTH_SPP)
        }

    /** Raw TCP print port (Brother's "standard TCP/IP port" is the JetDirect-style 9100). */
    val tcpPort: Int get() = RAW_PORT

    companion object {
        const val RAW_PORT = 9100

        /** Picks the model whose name prefix starts [deviceName] (Bluetooth name or mDNS instance name); case-insensitive. */
        fun fromName(deviceName: String?): BrotherModel? {
            val n = deviceName?.trim()?.lowercase().orEmpty()
            if (n.isEmpty()) return null
            return entries.firstOrNull { m -> m.namePrefixes.any { n.startsWith(it) || n.contains(it) } }
        }

        /** Recognises the model from status bytes 3 and 4; null when the pair is unknown. */
        fun fromStatusCodes(series: Int, model: Int): BrotherModel? =
            entries.firstOrNull { it.modelCode == model && it.seriesCode == series }
    }
}
