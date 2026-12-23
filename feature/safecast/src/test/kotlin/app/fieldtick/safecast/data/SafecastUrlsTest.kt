package app.fieldtick.safecast.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SafecastUrlsTest {
    @Test fun `measurements near uses lat lon distance in metres and caps the page`() {
        val u = SafecastUrls.measurementsNear(49.701234567, 13.95, 2500, "2016-01-01", 5000)
        assertThat(u).isEqualTo("/measurements.json?latitude=49.70123&longitude=13.95000&distance=2500&captured_after=2016-01-01&order=captured_at%20desc&per_page=1000")
    }

    @Test fun `import measurements and pages`() {
        assertThat(SafecastUrls.importMeasurements(10757)).isEqualTo("/measurements.json?measurement_import_id=10757&order=captured_at%20asc&per_page=1000")
        assertThat(SafecastUrls.import(10757)).isEqualTo("/bgeigie_imports/10757.json")
        assertThat(SafecastUrls.measurementPage(5)).isEqualTo("https://api.safecast.org/en-US/measurements/5")
        assertThat(SafecastUrls.importPage(10757)).isEqualTo("https://api.safecast.org/en-US/bgeigie_imports/10757")
        assertThat(SafecastUrls.searchImports("Příbram drive")).isEqualTo("/bgeigie_imports.json?q=P%C5%99%C3%ADbram%20drive&status=approved")
    }
}
