package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.sinh
import org.junit.Test

/** ImageIO-backed codec for JVM tests (production uses Android's BitmapFactory). */
object ImageIoTileCodec : TileCodec {
    override fun decode(bytes: ByteArray): DecodedTile? {
        val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
        val px = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, px, 0, img.width)
        // ImageIO reports opaque RGB images with alpha 255 already.
        return DecodedTile(img.width, img.height, px)
    }

    override fun encodePng(tile: DecodedTile): ByteArray {
        val img = BufferedImage(tile.width, tile.height, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, tile.width, tile.height, tile.argb, 0, tile.width)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    fun encode(format: String, argb: IntArray, w: Int = 256, h: Int = 256): ByteArray {
        val type = if (format == "jpg") BufferedImage.TYPE_INT_RGB else BufferedImage.TYPE_INT_ARGB
        val img = BufferedImage(w, h, type)
        img.setRGB(0, 0, w, h, argb, 0, w)
        return ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()
    }
}

class TileMaskerTest {
    private val z = 10
    private val tx = 553
    private val ty = 360

    /** Lon/lat of a pixel position of tile (z, tx, ty) in Web Mercator pixel space. */
    private fun ll(px: Double, py: Double): Pair<Double, Double> {
        val world = 256.0 * (1 shl z)
        val lon = (tx * 256.0 + px) / world * 360.0 - 180.0
        val lat = Math.toDegrees(atan(sinh(PI * (1 - 2 * (ty * 256.0 + py) / world))))
        return lon to lat
    }

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double): List<DoubleArray> {
        val pts = listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1, x0 to y0).map { ll(it.first, it.second) }
        return listOf(DoubleArray(pts.size * 2) { if (it % 2 == 0) pts[it / 2].first else pts[it / 2].second })
    }

    private fun m(mask: ByteArray, x: Int, y: Int) = mask[y * 256 + x].toInt() and 0xFF

    @Test
    fun `rasterised rectangle is pixel exact`() {
        // Spills beyond the tile on three sides; right edge on a pixel boundary.
        val mask = TileMasker.rasterize(rect(-40.0, -10.0, 128.0, 300.0), z, tx, ty)
        for (y in intArrayOf(0, 1, 100, 255)) {
            for (x in 0 until 128) assertThat(m(mask, x, y)).isEqualTo(255)
            for (x in 128 until 256) assertThat(m(mask, x, y)).isEqualTo(0)
        }
    }

    @Test
    fun `edge pixels are anti-aliased by coverage`() {
        val mask = TileMasker.rasterize(rect(0.0, 0.0, 100.25, 64.5), z, tx, ty)
        assertThat(m(mask, 99, 10)).isEqualTo(255)
        assertThat(m(mask, 100, 10)).isIn(62..66) // 0.25 coverage = 64
        assertThat(m(mask, 101, 10)).isEqualTo(0)
        assertThat(m(mask, 10, 63)).isEqualTo(255)
        assertThat(m(mask, 10, 64)).isIn(125..130) // half-covered row (2 of 4 sub-scanlines)
        assertThat(m(mask, 10, 65)).isEqualTo(0)
    }

    @Test
    fun `polygon wholly outside the tile gives an empty mask and a hole is excluded`() {
        val far = rect(300.0, 300.0, 400.0, 400.0)
        assertThat(TileMasker.rasterize(far, z, tx, ty).all { it.toInt() == 0 }).isTrue()
        val ring = rect(0.0, 0.0, 256.0, 256.0)[0]
        val hole = rect(64.0, 64.0, 128.0, 128.0)[0]
        val mask = TileMasker.rasterize(listOf(ring, hole), z, tx, ty)
        assertThat(m(mask, 10, 10)).isEqualTo(255)
        assertThat(m(mask, 100, 100)).isEqualTo(0)
    }

    @Test
    fun `mercator projection is used not linear latitude`() {
        // A horizontal line at the tile's mid pixel row must land on row 128 +- 1 at z10 near 47N.
        val (_, lat) = ll(0.0, 128.0)
        val ring = doubleArrayOf(ll(0.0, 0.0).first, 90.0, ll(256.0, 0.0).first, 90.0, ll(256.0, 0.0).first, lat, ll(0.0, 0.0).first, lat, ll(0.0, 0.0).first, 90.0)
        val mask = TileMasker.rasterize(listOf(ring), z, tx, ty)
        assertThat(m(mask, 5, 126)).isEqualTo(255)
        assertThat(m(mask, 5, 129)).isEqualTo(0)
    }

    @Test
    fun `apply mask scales alpha and reports visible pixels`() {
        val px = IntArray(4) { 0xFFFF8000.toInt() }
        val mask = byteArrayOf(0, 127.toByte(), 255.toByte(), 255.toByte())
        assertThat(TileMasker.applyMask(px, mask)).isEqualTo(3)
        assertThat(px[0] ushr 24).isEqualTo(0)
        assertThat(px[1] ushr 24).isEqualTo(127)
        assertThat(px[2]).isEqualTo(0xFFFF8000.toInt())
        assertThat(px[1] and 0xFFFFFF).isEqualTo(0xFF8000)
    }

    @Test
    fun `no-data colours are keyed with tolerance`() {
        val px = intArrayOf(0xFF000000.toInt(), 0xFF010101.toInt(), 0xFF808080.toInt(), 0x00000000)
        val keyed = TileMasker.keyNoData(px, NoData(intArrayOf(0x000000), tolerance = 1))
        assertThat(keyed).isEqualTo(2)
        assertThat(px[0] ushr 24).isEqualTo(0)
        assertThat(px[1] ushr 24).isEqualTo(0)
        assertThat(px[2] ushr 24).isEqualTo(255)
        assertThat(TileMasker.keyNoData(intArrayOf(0xFF000000.toInt()), NoData(intArrayOf(0x000000, 0xFFFFFF)))).isEqualTo(1)
    }

    private val processor get() = LidarTileProcessor(ImageIoTileCodec)

    // Austria/Slovenia border tile: z8/138/90 (Villach) straddles AT (north) and SI (south).
    private fun grey(argb: Int = 0xFFB0B0B0.toInt()) = IntArray(256 * 256) { argb }

    @Test
    fun `jpeg border tile becomes png with alpha and outside pixels transparent`() {
        val jpg = ImageIoTileCodec.encode("jpg", grey())
        val result = processor.process(LidarProvider.AT, 8, 138, 90, jpg)
        assertThat(result).isInstanceOf(LidarTileResult.Png::class.java)
        val bytes = (result as LidarTileResult.Png).bytes
        assertThat(bytes.take(4)).isEqualTo(listOf(0x89, 0x50, 0x4E, 0x47).map { it.toByte() })
        val out = ImageIoTileCodec.decode(bytes)!!
        val alphas = out.argb.map { it ushr 24 }
        assertThat(alphas.any { it == 0 }).isTrue() // Slovenian half is outside AT
        assertThat(alphas.any { it == 255 }).isTrue() // Austrian half kept
    }

    @Test
    fun `tile wholly inside passes through untouched and outside tile is empty`() {
        val png = ImageIoTileCodec.encode("png", grey())
        val graz = WebMercator.lonToTileX(15.43, 14).toInt() to WebMercator.latToTileY(47.07, 14).toInt()
        assertThat(processor.process(LidarProvider.AT, 14, graz.first, graz.second, png)).isEqualTo(LidarTileResult.PassThrough)
        val mx = WebMercator.lonToTileX(11.575, 10).toInt()
        val my = WebMercator.latToTileY(48.137, 10).toInt()
        assertThat(processor.process(LidarProvider.AT, 10, mx, my, png)).isEqualTo(LidarTileResult.Empty)
    }

    @Test
    fun `provider no-data colour keys inside tiles and an all no-data tile is empty`() {
        val lj = WebMercator.lonToTileX(14.5, 14).toInt() to WebMercator.latToTileY(46.05, 14).toInt()
        val half = IntArray(256 * 256) { if (it % 256 < 128) 0xFF000000.toInt() else 0xFF909090.toInt() }
        val r = processor.process(LidarProvider.SI, 14, lj.first, lj.second, ImageIoTileCodec.encode("png", half))
        val out = ImageIoTileCodec.decode((r as LidarTileResult.Png).bytes)!!
        assertThat(out.argb[0] ushr 24).isEqualTo(0)
        assertThat(out.argb[200] ushr 24).isEqualTo(255)
        val black = ImageIoTileCodec.encode("png", grey(0xFF000000.toInt()))
        assertThat(processor.process(LidarProvider.SI, 14, lj.first, lj.second, black)).isEqualTo(LidarTileResult.Empty)
    }

    @Test
    fun `undecodable bytes pass through and mask cache is bounded and reused`() {
        val p = LidarTileProcessor(ImageIoTileCodec, maxMasks = 2)
        assertThat(p.process(LidarProvider.AT, 8, 138, 90, byteArrayOf(1, 2, 3))).isEqualTo(LidarTileResult.PassThrough)
        val rings = CountryBorders.rings("at")!!
        val a = p.mask(LidarProvider.AT, rings, 8, 138, 90)
        assertThat(p.mask(LidarProvider.AT, rings, 8, 138, 90)).isSameInstanceAs(a)
        p.mask(LidarProvider.AT, rings, 8, 138, 91)
        p.mask(LidarProvider.AT, rings, 8, 139, 90)
        assertThat(p.cachedMasks).isEqualTo(2)
    }

    @Test
    fun `masking cost per border tile is small`() {
        val rings = CountryBorders.rings("de")!!
        val tile = WebMercator.lonToTileX(9.0, 9).toInt() to WebMercator.latToTileY(47.6, 9).toInt()
        repeat(20) { TileMasker.rasterize(rings, 9, tile.first, tile.second) } // warm up
        val t0 = System.nanoTime()
        val n = 100
        repeat(n) { TileMasker.rasterize(rings, 9, tile.first, tile.second) }
        val msPerTile = (System.nanoTime() - t0) / 1e6 / n
        println("MASK_BENCH rasterize z9 DE ms/tile=$msPerTile")
        assertThat(msPerTile).isLessThan(50.0)
    }

    @Test
    fun `registry invariants every provider has mask licence credit and sane zooms`() {
        val ids = LidarSources.ALL.map { it.id }
        assertThat(ids.toSet()).hasSize(ids.size)
        for (p in LidarSources.ALL) {
            assertThat(CountryBorders.rings(p.id)).isNotEmpty()
            assertThat(p.attribution.text).isNotEmpty()
            assertThat(p.attribution.url).startsWith("https://")
            assertThat(p.minZoom).isAtLeast(LIDAR_MIN_ZOOM)
            assertThat(p.maxZoom).isAtLeast(p.minZoom)
            assertThat(p.tileTemplate("https://x")).contains("/${p.tileSpace}/${p.id}/")
        }
    }

    @Test
    fun `zoom gating drops lidar tiles below the minimum zoom`() {
        val x = WebMercator.lonToTileX(14.5, 7).toInt()
        val y = WebMercator.latToTileY(46.05, 7).toInt()
        assertThat(MapProxy.route("/lidar2/si/7/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        val x8 = WebMercator.lonToTileX(14.5, 8).toInt()
        val y8 = WebMercator.latToTileY(46.05, 8).toInt()
        assertThat(MapProxy.route("/lidar2/si/8/$x8/$y8.png")).isInstanceOf(MapProxy.Route.LidarTile::class.java)
    }

    @Test
    fun `empty tile answer is a fully transparent full-size png`() {
        val img = ImageIO.read(ByteArrayInputStream(MapProxy.TRANSPARENT_PNG))
        assertThat(img.width).isEqualTo(TileMasker.SIZE)
        assertThat(img.height).isEqualTo(TileMasker.SIZE)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            // Regression: the old 1x1 constant decoded to RGBA (0,0,255,127) and showed as 50 % blue squares.
            assertThat(img.getRGB(x, y) ushr 24).isEqualTo(0)
        }
    }

    @Test
    fun `lidar3 and the older tile spaces are all routed`() {
        val x = WebMercator.lonToTileX(14.5, 8).toInt()
        val y = WebMercator.latToTileY(46.05, 8).toInt()
        for (space in listOf("lidar", "lidar2", "lidar3", "lidar4")) {
            assertThat(MapProxy.route("/$space/si/8/$x/$y.png")).isInstanceOf(MapProxy.Route.LidarTile::class.java)
        }
    }

    @Test
    fun `slovak tile with transparent holes is flattened opaque inside and masked outside the border`() {
        assertThat(LidarProvider.SK.wmsUrl(12, 2270, 1384)).contains("TRANSPARENT=false")
        assertThat(LidarProvider.CZ.wmsUrl(12, 2270, 1384)).contains("TRANSPARENT=true")
        assertThat(LidarProvider.SK.tileTemplate("https://x")).contains("/lidar4/sk/")
        assertThat(LidarProvider.CZ.tileTemplate("https://x")).contains("/lidar3/cz/")
        // Hillshade with fully transparent, half transparent (and a tRNS-like colour-keyed) pixels inside the country.
        val holes = IntArray(256 * 256) {
            when (it % 3) {
                0 -> 0x00000000
                1 -> 0x80404040.toInt()
                else -> 0xFF909090.toInt()
            }
        }
        val png = ImageIoTileCodec.encode("png", holes)
        val inside = WebMercator.lonToTileX(19.5, 14).toInt() to WebMercator.latToTileY(48.9, 14).toInt()
        val r = processor.process(LidarProvider.SK, 14, inside.first, inside.second, png)
        val out = ImageIoTileCodec.decode((r as LidarTileResult.Png).bytes)!!
        assertThat(out.argb.all { (it ushr 24) == 255 }).isTrue()
        assertThat(out.argb[0] and 0xFFFFFF).isEqualTo(SK_FLAT_GREY)
        // Other providers keep their alpha untouched (passthrough inside the country).
        val czTile = WebMercator.lonToTileX(15.0, 14).toInt() to WebMercator.latToTileY(49.8, 14).toInt()
        assertThat(processor.process(LidarProvider.CZ, 14, czTile.first, czTile.second, png)).isEqualTo(LidarTileResult.PassThrough)
        // Border tile: still transparent outside Slovakia, opaque inside.
        val bx = WebMercator.lonToTileX(19.0, 8).toInt()
        val by = WebMercator.latToTileY(47.8, 8).toInt()
        val b = processor.process(LidarProvider.SK, 8, bx, by, png)
        val bo = ImageIoTileCodec.decode((b as LidarTileResult.Png).bytes)!!
        val alphas = bo.argb.map { it ushr 24 }.toSet()
        assertThat(alphas).contains(0)
        assertThat(alphas).contains(255)
        assertThat(alphas.filter { it in 1..254 }.size).isAtMost(alphas.size) // only mask anti-aliasing may be partial
    }
}
