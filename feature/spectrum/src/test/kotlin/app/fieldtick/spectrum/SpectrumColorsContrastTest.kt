package app.fieldtick.spectrum

import androidx.compose.ui.graphics.toArgb
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.model.LevelPalette
import app.fieldtick.signal.spectrum.Series
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** The series colours have a light and a dark variant; each must stay visible on its scheme's surfaces (graphical objects, 3 to 1). */
class SpectrumColorsContrastTest {
    @Test
    fun `series colours reach 3 to 1 on their own scheme surfaces`() {
        for ((dark, scheme) in listOf(false to FieldTickPalettes.light, true to FieldTickPalettes.dark)) {
            for (series in Series.entries) {
                val colour = SpectrumColors.seriesColor(series, dark).toArgb()
                for (surface in listOf(scheme.surface, scheme.surfaceContainer, scheme.surfaceContainerHigh)) {
                    assertWithMessage("$series dark=$dark").that(LevelPalette.contrast(colour, surface.toArgb())).isAtLeast(3.0)
                }
            }
        }
    }

    @Test
    fun `text on a solid series pill reaches 4_5 to 1`() {
        for ((dark, scheme) in listOf(false to FieldTickPalettes.light, true to FieldTickPalettes.dark)) {
            val palette = SpectrumColors.from(scheme, highContrast = false)
            val onSeries = palette.onSeries.toArgb()
            for (series in Series.entries) {
                val colour = SpectrumColors.seriesColor(series, dark).toArgb()
                assertWithMessage("$series dark=$dark").that(LevelPalette.contrast(onSeries, colour)).isAtLeast(4.5)
            }
        }
    }
}
