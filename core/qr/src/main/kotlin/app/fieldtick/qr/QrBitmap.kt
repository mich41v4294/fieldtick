package app.fieldtick.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.floor

/** Modules of white border around the symbol that the QR standard asks for. */
const val QR_QUIET_MODULES = 4

/**
 * Renders [this] as a black-on-white bitmap with [modulePx] pixels per module and a [quietModules] white border.
 * Always black on white: scanners expect dark modules on a light ground, whatever the app theme is.
 */
fun QrMatrix.toBitmap(modulePx: Int, quietModules: Int = QR_QUIET_MODULES): Bitmap {
    require(modulePx > 0 && quietModules >= 0)
    val total = (size + 2 * quietModules) * modulePx
    val pixels = IntArray(total * total) { Color.WHITE }
    for (my in 0 until size) for (mx in 0 until size) {
        if (!get(mx, my)) continue
        val x0 = (mx + quietModules) * modulePx
        val y0 = (my + quietModules) * modulePx
        for (y in y0 until y0 + modulePx) java.util.Arrays.fill(pixels, y * total + x0, y * total + x0 + modulePx, Color.BLACK)
    }
    return Bitmap.createBitmap(pixels, total, total, Bitmap.Config.ARGB_8888)
}

/**
 * A QR code of [content] as a crisp, resolution-independent drawing (black modules on a white square with the
 * quiet zone), sized by the caller's modifier (it stays square). Content that does not fit a QR code draws nothing.
 */
@Composable
fun QrCodeImage(content: String, modifier: Modifier = Modifier, description: String? = null, ecc: QrEcc = QrEcc.M) {
    val matrix = remember(content, ecc) { runCatching { QrEncoder.encode(content, ecc) }.getOrNull() }
    val semantics = if (description != null) Modifier.semantics { contentDescription = description } else Modifier
    Canvas(modifier.aspectRatio(1f).then(semantics)) {
        drawRect(ComposeColor.White)
        val m = matrix ?: return@Canvas
        val modules = m.size + 2 * QR_QUIET_MODULES
        // Whole pixels per module keep the edges sharp; the remainder is added to the border.
        val module = floor(size.minDimension / modules).coerceAtLeast(1f)
        val origin = (size.minDimension - module * m.size) / 2f
        for (y in 0 until m.size) for (x in 0 until m.size) {
            if (m[x, y]) drawRect(ComposeColor.Black, Offset(origin + x * module, origin + y * module), Size(module, module))
        }
    }
}
