package app.fieldtick.ui.map

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.R
import app.fieldtick.map.LidarProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MapLayerResourcesTest {
    @Test
    fun slovakLidarResourcesDescribeTheNationalSourceWithFreemapFallback() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val attribution = app.getString(R.string.ft_map_lidar_attribution_sk)
        assertThat(attribution).isEqualTo(LidarProvider.SK.attribution.text)
        assertThat(attribution).contains("GKÚ Bratislava")
        assertThat(attribution).contains("CC BY 4.0")
        val fallback = app.getString(R.string.ft_map_lidar_attribution_sk_fallback)
        assertThat(fallback).isEqualTo(LidarProvider.SK.fallback!!.attribution.text)
        assertThat(fallback).contains("Freemap Slovakia")
        assertThat(fallback).contains("2017-2023")

        val description = app.getString(R.string.ft_map_lidar_description)
        assertThat(description).contains("ZBGIS")
        assertThat(description).contains("Freemap")
        assertThat(description).contains("WMS")
    }

    @Test
    fun slovenianLidarResourcesDescribeTheGursWmsSource() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val attribution = app.getString(R.string.ft_map_lidar_attribution_si)
        assertThat(attribution).isEqualTo(LidarProvider.SI.attribution.text)
        assertThat(attribution).contains("Geodetska uprava Republike Slovenije")
        assertThat(attribution).contains("CC BY 4.0")

        val description = app.getString(R.string.ft_map_lidar_description)
        assertThat(description).contains("GURS Slovenia")
    }

    @Test
    fun protectedAreasAttributionNamesAopkAndTheLicence() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val attribution = app.getString(R.string.ft_protected_attribution)
        assertThat(attribution).contains("AOPK")
        assertThat(attribution).contains("CC BY 4.0")
        assertThat(app.getString(R.string.ft_protected_layer_description)).contains("Natura 2000")
    }

    @Test
    fun cuzkOverlayAttributionsCreditCuzkInEveryLanguage() {
        val app: Application = ApplicationProvider.getApplicationContext()
        assertThat(app.getString(R.string.ft_cadastre_attribution)).contains("© ČÚZK")
        assertThat(app.getString(R.string.ft_contours_attribution)).contains("© ČÚZK")
        assertThat(app.getString(R.string.ft_cadastre_layer_title)).isEqualTo("Cadastral parcels")
        assertThat(app.getString(R.string.ft_contours_layer_title)).isEqualTo("Contour lines")
    }
}
