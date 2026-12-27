package app.fieldtick.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** A square QR symbol: [size] x [size] modules, no quiet zone. `true` = dark module. */
class QrMatrix internal constructor(val size: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && dark[y * size + x]

    override fun equals(other: Any?) = other is QrMatrix && other.size == size && other.dark.contentEquals(dark)
    override fun hashCode() = 31 * size + dark.contentHashCode()
}

/** Error-correction level: share of the symbol that may be damaged (L 7 %, M 15 %, Q 25 %, H 30 %). */
enum class QrEcc(internal val level: ErrorCorrectionLevel) { L(ErrorCorrectionLevel.L), M(ErrorCorrectionLevel.M), Q(ErrorCorrectionLevel.Q), H(ErrorCorrectionLevel.H) }

/**
 * QR encoder over zxing-core. Pure JVM. Text is encoded as UTF-8. For binary payloads (group join secrets etc.)
 * encode them as base32 / base45 *text* first: QR byte mode with arbitrary bytes round-trips through some scanners
 * with a charset guess, text in the alphanumeric range does not.
 */
object QrEncoder {
    /** Encodes [text]; throws [IllegalArgumentException] if it does not fit a QR code (about 2.3 kB at level M). */
    fun encode(text: String, ecc: QrEcc = QrEcc.M): QrMatrix {
        require(text.isNotEmpty()) { "empty QR content" }
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ecc.level,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 0,
        )
        val bits = try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        } catch (e: com.google.zxing.WriterException) {
            throw IllegalArgumentException("content does not fit a QR code", e)
        }
        val n = bits.width
        val dark = BooleanArray(n * n) { bits[it % n, it / n] }
        return QrMatrix(n, dark)
    }
}
