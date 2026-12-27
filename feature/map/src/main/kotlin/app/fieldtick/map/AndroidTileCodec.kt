package app.fieldtick.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Production [TileCodec]: decodes PNG/JPEG with BitmapFactory and writes PNG with alpha. */
object AndroidTileCodec : TileCodec {
    override fun decode(bytes: ByteArray): DecodedTile? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return try {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            DecodedTile(bmp.width, bmp.height, px)
        } finally {
            bmp.recycle()
        }
    }

    override fun encodePng(tile: DecodedTile): ByteArray {
        val bmp = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888)
        return try {
            bmp.setPixels(tile.argb, 0, tile.width, 0, 0, tile.width, tile.height)
            bmp.setHasAlpha(true)
            ByteArrayOutputStream(16 * 1024).also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }
}
