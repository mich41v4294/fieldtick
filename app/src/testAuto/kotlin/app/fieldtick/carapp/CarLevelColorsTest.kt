package app.fieldtick.carapp

import android.content.Context
import androidx.car.app.model.CarColor
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.R
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarLevelColorsTest {
    @Test fun calmHasNoColourAndEveryOtherLevelHasOne() {
        assertThat(CarLevelColors.carColorOf(AlarmLevel.NONE)).isNull()
        for (level in AlarmLevel.entries - AlarmLevel.NONE) assertThat(CarLevelColors.carColorOf(level)).isNotNull()
    }

    @Test fun mappingFollowsTheNearestHueTheLibraryAllows() {
        assertThat(CarLevelColors.carColorOf(AlarmLevel.NOTICE)).isEqualTo(CarColor.YELLOW)
        assertThat(CarLevelColors.carColorOf(AlarmLevel.WARNING)).isEqualTo(CarColor.YELLOW)
        assertThat(CarLevelColors.carColorOf(AlarmLevel.DANGER)).isEqualTo(CarColor.RED)
        assertThat(CarLevelColors.carColorOf(AlarmLevel.CONNECTION_LOST)).isEqualTo(CarColor.RED)
    }

    /** Levels that share a colour are told apart by their words (the strings `CarTemplates.levelText` shows), never by colour alone. */
    @Test fun levelsThatShareAColourDifferInWords() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        fun word(level: AlarmLevel) = ctx.getString(
            when (level) {
                AlarmLevel.NONE -> R.string.widget_level_none
                AlarmLevel.NOTICE -> R.string.widget_level_notice
                AlarmLevel.WARNING -> R.string.widget_level_warning
                AlarmLevel.DANGER -> R.string.widget_level_danger
                AlarmLevel.CONNECTION_LOST -> R.string.widget_level_lost
            },
        )
        for ((_, levels) in AlarmLevel.entries.groupBy { CarLevelColors.carColorOf(it)?.type }) {
            assertThat(levels.map(::word).toSet()).hasSize(levels.size)
        }
    }
}
