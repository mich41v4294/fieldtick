package app.fieldtick.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Glance has no theme to share, so the widget's level colours are tied to [LevelPalette] here, by day and by night. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WidgetLevelColoursTest {
    private fun context(night: Boolean): Context {
        val base: Context = ApplicationProvider.getApplicationContext()
        return base.createConfigurationContext(
            Configuration(base.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            },
        )
    }

    @Test
    fun levelColoursAreThePaletteLightByDayAndDarkByNight() {
        for (level in AlarmLevel.entries) {
            assertWithMessage("$level day").that(levelColor(level).getColor(context(false)).toArgb())
                .isEqualTo(LevelPalette.color(level, LevelPalette.Variant.LIGHT))
            assertWithMessage("$level night").that(levelColor(level).getColor(context(true)).toArgb())
                .isEqualTo(LevelPalette.color(level, LevelPalette.Variant.DARK))
        }
    }
}
