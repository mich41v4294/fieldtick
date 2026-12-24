package app.fieldtick.designsystem

import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeTest {
    @Test fun autoFollowsTheSystemTheme() {
        assertThat(resolveDarkTheme(DisplayConfig(), systemDark = false)).isFalse()
        assertThat(resolveDarkTheme(DisplayConfig(), systemDark = true)).isTrue()
    }

    @Test fun explicitAppearanceOverridesTheSystemTheme() {
        assertThat(
            resolveDarkTheme(DisplayConfig(appearance = AppearanceMode.LIGHT), systemDark = true),
        ).isFalse()
        assertThat(
            resolveDarkTheme(DisplayConfig(appearance = AppearanceMode.DARK), systemDark = false),
        ).isTrue()
    }
}
