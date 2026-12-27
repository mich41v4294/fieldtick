package app.fieldtick.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.FormatException
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** QR decoder over zxing-core, fed with an 8-bit luminance (Y) plane. Pure JVM; the camera analyzer calls it. */
object QrDecoder {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    /**
     * Decodes one QR code from a luminance plane of [width] x [height] pixels whose rows are [rowStride] bytes apart
     * (camera planes are padded). With [tryInverted] a light-on-dark code is read too. Returns the text, or null when
     * the frame holds no readable code.
     */
    fun decode(luma: ByteArray, width: Int, height: Int, rowStride: Int = width, tryInverted: Boolean = false): String? {
        require(width > 0 && height > 0 && rowStride >= width) { "bad plane geometry" }
        // The last camera row may be shorter than the stride: give zxing a buffer it can index fully.
        val data = if (luma.size >= rowStride * height) luma else luma.copyOf(rowStride * height)
        val source = PlanarYUVLuminanceSource(data, rowStride, height, 0, 0, width, height, false)
        val reader = QRCodeReader()
        fun read(bitmap: BinaryBitmap): String? = try {
            reader.decode(bitmap, hints).text
        } catch (_: NotFoundException) {
            null
        } catch (_: ChecksumException) {
            null
        } catch (_: FormatException) {
            null
        } finally {
            reader.reset()
        }
        return read(BinaryBitmap(HybridBinarizer(source)))
            ?: if (tryInverted) read(BinaryBitmap(HybridBinarizer(source.invert()))) else null
    }
}
