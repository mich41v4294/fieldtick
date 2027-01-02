package app.fieldtick.bfs.data

import app.fieldtick.map.GeoBounds
import com.google.common.truth.Truth.assertThat
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

class BfsUrlsTest {
    @Test
    fun `bbox is latitude first with the EPSG 4326 URN`() {
        val u = ("https://x" + BfsUrls.stationsIn(GeoBounds(50.0, 12.0, 50.3, 12.4))).toHttpUrl()
        assertThat(u.encodedPath).isEqualTo("/ogc/opendata/ows")
        assertThat(u.queryParameter("bbox")).isEqualTo("50.0000,12.0000,50.3000,12.4000,urn:ogc:def:crs:EPSG::4326")
        assertThat(u.queryParameter("typeNames")).isEqualTo("opendata:odlinfo_odl_1h_latest")
        assertThat(u.queryParameter("srsName")).isEqualTo("EPSG:4326")
        assertThat(u.queryParameter("outputFormat")).isEqualTo("application/json")
    }

    @Test
    fun `only the box is sent`() {
        val path = BfsUrls.stationsIn(GeoBounds(50.0, 12.0, 50.3, 12.4))
        assertThat(path).doesNotContain("lat=")
        assertThat(path.substringAfter("?").split("&").map { it.substringBefore("=") })
            .containsExactly("service", "version", "request", "typeNames", "outputFormat", "srsName", "count", "bbox")
    }
}
