package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.sessions.chart.ProfileAxis
import app.fieldtick.sessions.model.ElevationProfileUi
import app.fieldtick.sessions.ui.chart.ElevationProfileChart
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Capture-only renders of the elevation + dose profile (light, dark, Czech at font 1.5, wide window, both axes). No goldens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h700dp-xxhdpi")
class ElevationProfileShotTest {
    @get:Rule val rule = createComposeRule()

    private val ui: ElevationProfileUi = run {
        val inputs = List(300) { i ->
            val frac = i / 299.0
            ProfileInput(
                5_000_000L + i * 4_000L, frac * 2_000.0, 50.0 + frac * 0.02, 12.0,
                altitudeM = 300.0 + 60.0 * kotlin.math.sin(frac * 6.0) + 40.0 * frac, pressureHpa = null,
                doseRateMicroSvH = if (i in 190..215) 1.8 else 0.12 + 0.02 * kotlin.math.sin(i / 7.0),
            )
        }
        val p = ElevationProfiles.build(inputs)!!
        ElevationProfileUi(p, p.points.map { if (it.doseRateMicroSvH ?: 0.0 > 1.0) 0xFFD84315.toInt() else 0xFF2E7D5B.toInt() })
    }

    private fun shot(name: String, dark: Boolean = false, font: Float = 1f, qualifiers: String? = null, axis: ProfileAxis = ProfileAxis.DISTANCE) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        rule.snap("elevation_profile_$name", dark = dark, fontScale = font) {
            Box(Modifier.fillMaxWidth().height(380.dp)) { ElevationProfileChart(ui, axis, null, {}) }
        }
    }

    @Test fun light() = shot("light")
    @Test fun dark() = shot("dark", dark = true)
    @Test fun csFont15() = shot("cs_font15", font = 1.5f, qualifiers = "+cs")
    @Test fun tablet() = shot("tablet", qualifiers = "w1000dp-h700dp-xhdpi")
    @Test fun timeAxis() = shot("time", axis = ProfileAxis.TIME)
}
