package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The black scan collars of the ČÚZK archive years. The two sample tiles are 256 px tiles of the public 1998 layer asked for with
 * TRANSPARENT=TRUE (open data, © ČÚZK); the rest are synthetic.
 */
class CollarTest {
    private val clear = 0x00000000
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun image(w: Int, h: Int, fill: (x: Int, y: Int) -> Int): IntArray = IntArray(w * h) { fill(it % w, it / w) }

    private fun sample(name: String): DecodedTile =
        ImageIoTileCodec.decode(javaClass.getResourceAsStream("/app/fieldtick/map/$name")!!.readBytes())!!

    @Test fun `a black collar next to no data goes, the photo stays`() {
        // x 0..9 no data, 10..15 black collar (0 with a fringe up to 11), 16.. photo
        val px = image(32, 8) { x, _ -> when { x < 10 -> clear; x < 15 -> grey(0); x < 16 -> grey(11); else -> grey(120) } }
        val keyed = TileMasker.keyCollar(px, 32, 8)
        assertThat(keyed).isEqualTo(6 * 8)
        for (x in 0 until 16) assertThat(px[x] ushr 24).isEqualTo(0)
        for (x in 16 until 32) assertThat(px[x]).isEqualTo(grey(120))
    }

    @Test fun `a dark shadow inside the photo stays`() {
        val px = image(32, 32) { x, y -> if (x in 10..14 && y in 10..14) grey(0) else grey(90) }
        assertThat(TileMasker.keyCollar(px, 32, 32)).isEqualTo(0)
        assertThat(px.count { it ushr 24 != 0 }).isEqualTo(32 * 32)
    }

    @Test fun `a shadow that touches no data goes with the collar but a lighter level stops the fill`() {
        val px = image(16, 4) { x, _ -> when { x < 4 -> clear; x < 8 -> grey(0); x < 10 -> grey(13); else -> grey(0) } }
        TileMasker.keyCollar(px, 16, 4)
        assertThat(px[5] ushr 24).isEqualTo(0)
        assertThat(px[8]).isEqualTo(grey(13))
        assertThat(px[12]).isEqualTo(grey(0))
    }

    @Test fun `eight-connected, a corner touch counts`() {
        val px = image(4, 4) { x, y -> if (x == 0 && y == 0) clear else if (x == 1 && y == 1) grey(0) else grey(200) }
        assertThat(TileMasker.keyCollar(px, 4, 4)).isEqualTo(1)
        assertThat(px[5] ushr 24).isEqualTo(0)
    }

    @Test fun `an image that is black end to end is all collar`() {
        val px = image(16, 16) { _, _ -> grey(3) }
        assertThat(TileMasker.keyCollar(px, 16, 16)).isEqualTo(256)
        assertThat(TileMasker.hasVisible(px)).isFalse()
    }

    @Test fun `a collar at the tile edge with no no-data in the tile stays as a sliver`() {
        val px = image(16, 16) { x, _ -> if (x < 3) grey(0) else grey(150) }
        assertThat(TileMasker.keyCollar(px, 16, 16)).isEqualTo(0)
    }

    @Test fun `a tile without dark pixels is left alone and passes through`() {
        val bytes = ImageIoTileCodec.encode("png", IntArray(256 * 256) { grey(100) })
        assertThat(cleanCollarTile(ImageIoTileCodec, bytes)).isEqualTo(LidarTileResult.PassThrough)
    }

    @Test fun `a fully transparent tile becomes the empty tile`() {
        val bytes = ImageIoTileCodec.encode("png", IntArray(256 * 256) { clear })
        assertThat(cleanCollarTile(ImageIoTileCodec, bytes)).isEqualTo(LidarTileResult.Empty)
    }

    @Test fun `a tile with a collar is re-encoded without it`() {
        val bytes = ImageIoTileCodec.encode("png", IntArray(256 * 256) { i -> if (i % 256 < 100) clear else if (i % 256 < 120) grey(0) else grey(80) })
        val result = cleanCollarTile(ImageIoTileCodec, bytes) as LidarTileResult.Png
        val out = ImageIoTileCodec.decode(result.bytes)!!
        assertThat(out.argb[110] ushr 24).isEqualTo(0)
        assertThat(out.argb[130]).isEqualTo(grey(80))
    }

    @Test fun `an undecodable body passes through`() {
        assertThat(cleanCollarTile(ImageIoTileCodec, byteArrayOf(1, 2, 3))).isEqualTo(LidarTileResult.PassThrough)
    }

    @Test fun `the real collars of the archive samples are removed and no dark pixel touches no data afterwards`() {
        for (name in listOf("cuzk-collar-1.png", "cuzk-collar-2.png")) {
            val tile = sample(name)
            val before = tile.argb.copyOf()
            val transparentBefore = before.count { it ushr 24 == 0 }
            val keyed = TileMasker.keyCollar(tile.argb, tile.width, tile.height)
            assertThat(keyed).isGreaterThan(4000)
            // Only near-black pixels were touched.
            for (i in before.indices) if (tile.argb[i] != before[i]) {
                assertThat(before[i] and 0xFF).isAtMost(TileMasker.COLLAR_MAX_LEVEL)
            }
            assertThat(tile.argb.count { it ushr 24 == 0 }).isEqualTo(transparentBefore + keyed)
            // The rule is a fixed point: a second pass finds nothing more next to the no-data area.
            assertThat(TileMasker.keyCollar(tile.argb, tile.width, tile.height)).isEqualTo(0)
            assertThat(TileMasker.hasVisible(tile.argb)).isTrue()
        }
    }

    @Test fun `the collar of one year never covers the imagery of another`() {
        // Year A (top) has no data on the left, a collar 10..14 and photo 15..; year B (below) has photo everywhere.
        val a = DecodedTile(32, 4, image(32, 4) { x, _ -> when { x < 10 -> clear; x < 15 -> grey(0); else -> grey(200) } })
        val b = DecodedTile(32, 4, image(32, 4) { _, _ -> grey(60) })
        val out = TileMasker.composeLayers(listOf(a, b))!!
        for (x in 0 until 15) assertThat(out.argb[x]).isEqualTo(grey(60))
        for (x in 15 until 32) assertThat(out.argb[x]).isEqualTo(grey(200))
    }

    @Test fun `the top year wins where both have imagery and no data stays transparent`() {
        val a = DecodedTile(4, 1, intArrayOf(clear, grey(200), grey(200), clear))
        val b = DecodedTile(4, 1, intArrayOf(clear, clear, grey(60), grey(60)))
        assertThat(TileMasker.composeLayers(listOf(a, b))!!.argb).isEqualTo(intArrayOf(clear, grey(200), grey(200), grey(60)))
        assertThat(TileMasker.composeLayers(listOf(b, a))!!.argb).isEqualTo(intArrayOf(clear, grey(200), grey(60), grey(60)))
        assertThat(TileMasker.composeLayers(listOf(null, null))).isNull()
    }

    @Test fun `a year that fails is left out and the tile is marked incomplete, all failing is an error`() {
        val year = DecodedTile(4, 1, intArrayOf(clear, grey(90), grey(90), grey(90)))
        val png = { url: String -> if (url == "bad") null else DecodedTile(4, 1, year.argb.copyOf()) }
        val partial = ArchiveCompositor(ImageIoTileCodec, png).compose(listOf("bad", "good"))!!
        assertThat(partial.complete).isFalse()
        assertThat(ImageIoTileCodec.decode(partial.png!!)!!.argb[1]).isEqualTo(grey(90))
        val thrown = ArchiveCompositor(ImageIoTileCodec) { error("boom") }.compose(listOf("a", "b"))
        assertThat(thrown).isNull()
        assertThat(ArchiveCompositor(ImageIoTileCodec, png).compose(emptyList())!!.png).isNull()
        val complete = ArchiveCompositor(ImageIoTileCodec, png).compose(listOf("good"))!!
        assertThat(complete.complete).isTrue()
    }
}
