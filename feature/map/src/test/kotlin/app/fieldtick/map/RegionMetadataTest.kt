package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RegionMetadataTest {
    @Test
    fun `round trips including awkward names`() {
        val m = RegionMetadata(
            name = "Jáchymov = důl \"Svornost\"\nřádek & 100%",
            styleId = "topo",
            bounds = GeoBounds(50.35, 12.88, 50.395, 12.95),
            minZoom = 9, maxZoom = 16, createdWallMs = 1_766_000_000_123,
            wantActive = false, limitReached = true, estimatedBytes = 1234, byteGuard = 99,
        )
        assertThat(RegionMetadata.decode(m.encode())).isEqualTo(m)
    }

    @Test
    fun `foreign or corrupt metadata decodes to null`() {
        assertThat(RegionMetadata.decode(null)).isNull()
        assertThat(RegionMetadata.decode(ByteArray(0))).isNull()
        assertThat(RegionMetadata.decode("{\"name\":\"x\"}".toByteArray())).isNull()
        assertThat(RegionMetadata.decode("fieldtick-region/1\nname=x\n".toByteArray())).isNull() // missing fields
    }

    @Test
    fun `unknown keys are ignored and optional ones default`() {
        val text = "fieldtick-region/1\nname=a\nstyle=satellite\ns=1\nw=2\nn=3\ne=4\nminz=5\nmaxz=6\nfuture=zzz\n"
        val m = RegionMetadata.decode(text.toByteArray())!!
        assertThat(m.styleId).isEqualTo("satellite")
        assertThat(m.wantActive).isFalse()
        assertThat(m.byteGuard).isEqualTo(0L)
    }
}
