package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflinePlannerTest {
    private val small = GeoBounds(50.0, 14.0, 50.01, 14.02)
    private val jachymov = GeoBounds(50.35, 12.88, 50.395, 12.95)

    @Test
    fun `tile count matches MapLibre util tileCount (hand computed)`() {
        assertThat((10..15).map { OfflinePlanner.tileCount(small, it) }).containsExactly(1L, 1L, 2L, 4L, 4L, 9L).inOrder()
        assertThat(OfflinePlanner.tileCount(small, 0)).isEqualTo(1L)
    }

    @Test
    fun `covering zoom floors for vector and rounds for 256px raster`() {
        val vec = TileSourceSpec("v", TileProvider.OPENFREEMAP, TileSourceType.VECTOR, 512, 0, 14)
        val ras = TileSourceSpec("r", TileProvider.CUZK, TileSourceType.RASTER, 256, 7, 20)
        assertThat(OfflinePlanner.coveringZoomLevel(12.7, vec)).isEqualTo(12)
        assertThat(OfflinePlanner.coveringZoomLevel(12.0, ras)).isEqualTo(13)
        assertThat(OfflinePlanner.coveringZoomLevel(12.4, ras)).isEqualTo(13)
        assertThat(OfflinePlanner.coveringRange(vec, 9.0, 16.0)).isEqualTo(9..14)
        assertThat(OfflinePlanner.coveringRange(ras, 3.0, 5.0)).isNull() // below source min zoom
        assertThat(OfflinePlanner.coveringRange(ras, 5.0, 18.0)).isEqualTo(7..19)
    }

    @Test
    fun `topo estimate counts vector, natural earth and DEM separately`() {
        val e = OfflinePlanner.estimate(OfflineRequest("j", BaseMap.TOPO, jachymov, 9, 16))
        val ofm = e.perProvider.single { it.provider == TileProvider.OPENFREEMAP }
        val dem = e.perProvider.single { it.provider == TileProvider.AWS_TERRAIN }
        assertThat(ofm.tiles).isEqualTo(25L) // z9..14 vector; ne2 (≤ z6) not needed at z ≥ 9
        assertThat(dem.tiles).isEqualTo(4L) // raster-dem 256 px: z10..12
        assertThat(e.allowed).isTrue()
        // Guard = OpenFreeMap cap + DEM estimate (no extra headroom the OFM part could borrow).
        assertThat(e.byteGuard).isEqualTo(50L * 1024 * 1024 + dem.bytes)
        assertThat(OfflinePlanner.estimate(OfflineRequest("s", BaseMap.SATELLITE, jachymov, 12, 14)).byteGuard).isNull()
    }

    @Test
    fun `natural earth raster is included at low zooms`() {
        val e = OfflinePlanner.estimate(OfflineRequest("x", BaseMap.STANDARD, jachymov, 3, 5))
        // vector z3..5 (3 tiles) + ne2 raster z4..6 (3 tiles)
        assertThat(e.perProvider.single().tiles).isEqualTo(6L)
    }

    @Test
    fun `openfreemap limit blocks oversized downloads with advice`() {
        val big = GeoBounds(49.0, 12.0, 51.0, 18.0)
        val e = OfflinePlanner.estimate(OfflineRequest("cz", BaseMap.TOPO, big, 9, 16))
        assertThat(e.allowed).isFalse()
        val block = e.blocked as OfflineBlock.TooManyTiles
        assertThat(block.provider).isEqualTo(TileProvider.OPENFREEMAP)
        assertThat(block.limit).isEqualTo(3000)
        assertThat(block.tiles).isGreaterThan(3000L)
    }

    @Test
    fun `byte limit is enforced too`() {
        // 2,752 vector tiles: under 3,000 tiles but over 50 MB at the 22 kB estimate.
        val b = GeoBounds(49.7, 13.8, 50.3, 15.2)
        val e = OfflinePlanner.estimate(OfflineRequest("b", BaseMap.STANDARD, b, 14, 14))
        assertThat(e.tiles).isLessThan(3000L)
        assertThat(e.tiles * TileProvider.OPENFREEMAP.avgTileBytes).isGreaterThan(50L * 1024 * 1024)
        assertThat(e.allowed).isFalse()
        assertThat(e.blocked).isInstanceOf(OfflineBlock.TooManyBytes::class.java)
    }

    @Test
    fun `satellite only counts the country that covers the area`() {
        val e = OfflinePlanner.estimate(OfflineRequest("a", BaseMap.SATELLITE, jachymov, 12, 17))
        assertThat(e.perProvider.map { it.provider }).containsExactly(TileProvider.CUZK)
        val sk = GeoBounds(48.70, 21.20, 48.75, 21.30) // Košice
        val e2 = OfflinePlanner.estimate(OfflineRequest("k", BaseMap.SATELLITE, sk, 12, 16))
        assertThat(e2.perProvider.map { it.provider }).containsExactly(TileProvider.GKU_SK)
        val vienna = GeoBounds(48.18, 16.30, 48.24, 16.42)
        assertThat(OfflinePlanner.estimate(OfflineRequest("w", BaseMap.SATELLITE, vienna, 12, 16)).blocked)
            .isEqualTo(OfflineBlock.NoCoverage)
    }

    @Test
    fun `invalid requests are blocked`() {
        assertThat(OfflinePlanner.estimate(OfflineRequest("", BaseMap.TOPO, small, 10, 9)).allowed).isFalse()
        assertThat(OfflinePlanner.estimate(OfflineRequest("", BaseMap.TOPO, GeoBounds(51.0, 14.0, 50.0, 15.0), 9, 12)).allowed).isFalse()
        assertThat(OfflinePlanner.estimate(OfflineRequest("", BaseMap.TOPO, small, 9, 22)).allowed).isFalse()
    }

    @Test
    fun `suggested max zoom fits the limit`() {
        val area = GeoBounds(50.30, 12.80, 50.45, 13.05)
        val z = OfflinePlanner.suggestMaxZoom(BaseMap.SATELLITE, area, 10)!!
        assertThat(OfflinePlanner.estimate(OfflineRequest("", BaseMap.SATELLITE, area, 10, z)).allowed).isTrue()
        if (z < BaseMap.SATELLITE.maxUsefulZoom) {
            assertThat(OfflinePlanner.estimate(OfflineRequest("", BaseMap.SATELLITE, area, 10, z + 1)).allowed).isFalse()
        }
        assertThat(OfflinePlanner.suggestMaxZoom(BaseMap.TOPO, jachymov, 9)).isEqualTo(BaseMap.TOPO.maxUsefulZoom)
    }

    @Test
    fun `small vector region still counts the glyph and sprite overhead`() {
        val area = GeoBounds(50.37, 12.90, 50.39, 12.93) // about 1.2 x 2.4 km
        val e = OfflinePlanner.estimate(OfflineRequest("a", BaseMap.TOPO, area, 10, 16))
        assertThat(e.bytes).isAtLeast(OfflinePlanner.VECTOR_STYLE_OVERHEAD_BYTES)
        // The measured real size was 6.7 MB: it must lie inside the shown range.
        assertThat(6_700_000L).isIn(com.google.common.collect.Range.closed(e.bytesRange.first, e.bytesRange.last))
        assertThat(e.bytesRange.first).isLessThan(e.bytesRange.last)
    }

    @Test
    fun `overhead is counted once per estimate and the range text has two ends`() {
        val e = OfflinePlanner.estimate(OfflineRequest("a", BaseMap.TOPO, small, 10, 12))
        val tilesOnly = e.perProvider.sumOf { it.tiles * it.provider.avgTileBytes }
        assertThat(e.bytes - tilesOnly).isEqualTo(OfflinePlanner.VECTOR_STYLE_OVERHEAD_BYTES)
        assertThat(OfflinePlanner.formatBytesRange(5_000_000L..9_000_000L)).isEqualTo("4.8\u00A0MB\u00A0–\u00A08.6\u00A0MB")
        assertThat(OfflinePlanner.formatBytesRange(0L..0L)).isEqualTo("0\u00A0B")
    }

    @Test
    fun `the file count in the estimate matches the unit of the running download`() {
        // A 55-tile vector area downloaded 351 files in the field: the glyph and sprite files count too.
        val e = OfflinePlanner.estimate(OfflineRequest("a", BaseMap.TOPO, small, 10, 12))
        assertThat(e.styleResources).isEqualTo(OfflinePlanner.VECTOR_STYLE_OVERHEAD_RESOURCES)
        assertThat(e.files).isEqualTo(e.tiles + OfflinePlanner.VECTOR_STYLE_OVERHEAD_RESOURCES)
        assertThat(e.files).isGreaterThan(e.tiles)
    }

    @Test
    fun `bytes formatting`() {
        assertThat(OfflinePlanner.formatBytes(512)).isEqualTo("512\u00A0B")
        assertThat(OfflinePlanner.formatBytes(2048)).isEqualTo("2\u00A0kB")
        assertThat(OfflinePlanner.formatBytes(5L * 1024 * 1024 + 1)).isEqualTo("5.0\u00A0MB")
        assertThat(OfflinePlanner.formatBytes(3L * 1024 * 1024 * 1024)).isEqualTo("3.00\u00A0GB")
    }
}
