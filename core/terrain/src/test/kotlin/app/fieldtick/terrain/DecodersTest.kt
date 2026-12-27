package app.fieldtick.terrain

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DecodersTest {
    private val z = FloatArray(7 * 5) { (it * 1.5f) - 3f }

    @Test fun realCzechStyleTiledArcGisFileDecodes() {
        // Real response of an ArcGIS ImageServer (AHN4, 20 x 20, one 128 x 128 tile, uncompressed F32, GeoTIFF).
        val r = Tiff.decode(Fixtures.gunzipResource("nl_ahn4_20x20_f32.tif.gz"))!!
        assertThat(r.width).isEqualTo(20)
        assertThat(r.height).isEqualTo(20)
        assertThat(r.z.size).isEqualTo(400)
        assertThat(r.z.count { it.isNaN() }).isEqualTo(0)
        // Dutch ground in that spot lies a few metres above sea level; the padding of the tile is never read.
        assertThat(r.z.all { it in -5f..40f }).isTrue()
    }

    @Test fun realWcsFloatFileKeepsItsGeoreference() {
        val r = Tiff.decode(Fixtures.resource("pl_nmt_10x10_f32.tif"))!!
        assertThat(r.width).isEqualTo(10)
        assertThat(r.z[0]).isWithin(0.01f).of(209.75f)
        assertThat(r.west).isWithin(1e-9).of(19.94)
        assertThat(r.north).isWithin(1e-9).of(50.061)
        assertThat(r.pixelDx).isWithin(1e-9).of(1e-4)
        val g = r.toGrid(50.0, 19.0, 50.1, 19.1)
        assertThat(g.west).isWithin(1e-9).of(19.94)
        assertThat(g.south).isWithin(1e-9).of(50.060)
        assertThat(g.cellSizeM).isWithin(0.5).of(7.2) // 1e-4 deg of longitude at 50 N
    }

    @Test fun realInt16FileGivesWholeMetres() {
        val r = Tiff.decode(Fixtures.resource("es_mdt05_10x10_int16.tif"))!!
        assertThat(r.z[0]).isEqualTo(590f)
        assertThat(r.z.all { it in 560f..650f }).isTrue()
    }

    @Test fun realIgnBilIsLittleEndianFloatsNorthRowFirst() {
        for (f in listOf("fr_rgealti_4x4.bil", "fr_lidarhd_4x4.bil")) {
            val r = Bil32.decode(Fixtures.resource(f), 4, 4)!!
            assertThat(r.z[0]).isWithin(0.2f).of(175.7f)
            assertThat(r.z[15]).isWithin(5.0f).of(174.5f)
        }
        assertThat(Bil32.decode(ByteArray(63), 4, 4)).isNull()
        assertThat(Bil32.decode("<ServiceException/>".toByteArray(), 4, 4)).isNull()
    }

    @Test fun stripAndTileLayoutsAndByteOrdersAgree() {
        val base = Tiff.decode(Fixtures.tiff(7, 5, z))!!
        assertThat(base.z).isEqualTo(z)
        for (bytes in listOf(
            Fixtures.tiff(7, 5, z, bigEndian = true),
            Fixtures.tiff(7, 5, z, rowsPerStrip = 2),
            Fixtures.tiff(7, 5, z, tile = 4),
            Fixtures.tiff(7, 5, z, tile = 4, bigEndian = true),
            Fixtures.tiff(7, 5, z, deflate = true, rowsPerStrip = 2),
            Fixtures.tiff(7, 5, z, tile = 4, deflate = true),
        )) assertThat(Tiff.decode(bytes)!!.z).isEqualTo(z)
    }

    @Test fun integerSamplesAndGeoreferenceFromTags() {
        val ints = FloatArray(35) { (it * 7 - 20).toFloat() }
        val r = Tiff.decode(Fixtures.tiff(7, 5, ints, kind = "i16", geo = doubleArrayOf(0.001, 0.002, 14.0, 50.0)))!!
        assertThat(r.z).isEqualTo(ints)
        assertThat(r.west).isWithin(1e-12).of(14.0)
        assertThat(r.north).isWithin(1e-12).of(50.0)
        assertThat(r.pixelDy).isWithin(1e-12).of(0.002)
    }

    @Test fun noDataSentinelsBecomeNaN() {
        val v = floatArrayOf(10f, -9999f, -3.4028235e38f, 12f, Float.NaN, 9999f, 100f, 101f, 102f, 103f)
        val r = Tiff.decode(Fixtures.tiff(5, 2, v))!!
        assertThat(r.z[0]).isEqualTo(10f)
        for (i in listOf(1, 2, 4, 5)) assertThat(r.z[i].isNaN()).isTrue()
        val s = Tiff.decode(Fixtures.tiff(2, 1, floatArrayOf(-32768f, 5f), kind = "i16"))!!
        assertThat(s.z[0].isNaN()).isTrue()
    }

    @Test fun unsupportedOrBrokenFilesReturnNull() {
        assertThat(Tiff.decode(ByteArray(0))).isNull()
        assertThat(Tiff.decode("<html>error</html>".toByteArray())).isNull()
        assertThat(Tiff.decode(Fixtures.tiff(7, 5, z, predictor = 3))).isNull()
        val good = Fixtures.tiff(7, 5, z)
        assertThat(Tiff.decode(good.copyOf(good.size - 40))).isNull() // truncated pixel data
        assertThat(Tiff.decode(good.copyOf(30))).isNull()
        val rnd = java.util.Random(1)
        repeat(50) { Tiff.decode(ByteArray(300).also { rnd.nextBytes(it); it[0] = 'I'.code.toByte(); it[1] = 'I'.code.toByte(); it[2] = 42; it[3] = 0 }) }
    }

    @Test fun terrariumPngAllFiltersAndAlpha() {
        val w = 6
        val h = 4
        val heights = DoubleArray(w * h) { 100.0 + it * 12.5 - 7 }
        val rgb = IntArray(w * h) { Fixtures.terrarium(heights[it]) }
        for (filter in 0..4) for (ch in listOf(3, 4)) {
            val img = Png.decode(Fixtures.png(w, h, rgb, filter, ch))!!
            assertThat(img.width).isEqualTo(w)
            assertThat(img.rgb).isEqualTo(rgb)
        }
        val img = Png.decode(Fixtures.png(w, h, rgb))!!
        for (i in heights.indices) assertThat(Png.terrarium(img.rgb[i]).toDouble()).isWithin(0.01).of(heights[i])
        assertThat(Png.terrarium(0x800000)).isEqualTo(0f) // sea level
    }

    @Test fun corruptCompressedDataIsNullNotACrash() {
        val z = FloatArray(35) { it.toFloat() }
        val tif = Fixtures.tiff(7, 5, z, deflate = true, rowsPerStrip = 5)
        for (i in 150 until tif.size) tif[i] = (tif[i].toInt() xor 0x5A).toByte()
        assertThat(Tiff.decode(tif)).isNull()
        val png = Fixtures.png(8, 8, IntArray(64) { it * 977 })
        for (i in 40 until png.size - 20) png[i] = (png[i].toInt() xor 0x33).toByte()
        assertThat(Png.decode(png)).isNull()
    }

    @Test fun brokenPngReturnsNull() {
        assertThat(Png.decode(ByteArray(10))).isNull()
        val good = Fixtures.png(4, 4, IntArray(16))
        assertThat(Png.decode(good.copyOf(good.size / 2))).isNull()
        assertThat(Png.decode("not a png at all, just text of some length........".toByteArray())).isNull()
    }
}
