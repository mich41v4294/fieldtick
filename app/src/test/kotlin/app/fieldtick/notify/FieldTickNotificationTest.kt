package app.fieldtick.notify

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FieldTickNotificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun nightContext(night: Boolean): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        },
    )

    @Test
    fun everyCardCarriesTheAppIcon() {
        val n = FieldTickNotification.base(context, "ch").build()
        assertThat(n.smallIcon.resId).isEqualTo(FieldTickNotification.SMALL_ICON)
    }

    @Test
    fun aCardWithoutALevelKeepsTheSystemAccent() {
        assertThat(FieldTickNotification.base(context, "ch").build().color).isEqualTo(0)
    }

    @Test
    fun aLevelCardUsesTheSharedPaletteForTheCurrentShade() {
        for (level in AlarmLevel.entries) {
            val day = FieldTickNotification.base(nightContext(false), "ch", level).build().color
            val night = FieldTickNotification.base(nightContext(true), "ch", level).build().color
            assertThat(day).isEqualTo(LevelPalette.color(level, LevelPalette.Variant.LIGHT))
            assertThat(night).isEqualTo(LevelPalette.color(level, LevelPalette.Variant.DARK))
        }
    }
}
