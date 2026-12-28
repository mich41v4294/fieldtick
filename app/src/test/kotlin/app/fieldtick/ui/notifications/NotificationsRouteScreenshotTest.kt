package app.fieldtick.ui.notifications

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.R
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.notify.NotificationChannels
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Notifications in Czech on a 360 dp phone at font scale 1.0, 1.5 and 2.0. The channels are created as the app
 * creates them, so the high-importance ones show the longest status ("Zapnuto, zobrazí se na obrazovce"). The status must
 * never squeeze the channel name and description (they used to be written one letter per line), and every row stays one
 * tappable element that speaks its name, description and status. Pictures go to build/ only (`-Proborazzi.test.record=true`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "cs-rCZ-w360dp-h3000dp-xhdpi")
class NotificationsRouteScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun channels() {
        shadowOf(app).grantPermissions("android.permission.POST_NOTIFICATIONS")
        NotificationChannels.ensure(app)
    }

    private fun shot(font: Float, name: String) {
        RuntimeEnvironment.setFontScale(font)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = true, colorScheme = FieldTickPalettes.dark) {
                NotificationsRoute(onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/notifications_cs_360_$name.png")
        assertRowsReadable()
    }

    /** Layouts of every text node (unmerged tree) that shows exactly [text]. */
    private fun layoutsOf(text: String): List<TextLayoutResult> =
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().also { assertThat(it).isNotEmpty() }.map { node ->
            mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
        }

    /**
     * Every channel row: name and description keep a readable line length (the bug left them one letter per line), the
     * status chip does not end in an ellipsis, and the row is one clickable node whose merged text has name, description and status.
     */
    private fun assertRowsReadable() {
        for (spec in NotificationChannels.specs) {
            val title = app.getString(spec.name)
            val description = app.getString(spec.description)
            for (text in listOf(title, description)) {
                val layout = layoutsOf(text).single()
                assertWithMessage("characters per line of \"$text\"").that(text.length / layout.lineCount).isAtLeast(6)
            }
            val row = compose.onNode(hasClickAction() and hasText(title)).fetchSemanticsNode()
            val texts = row.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" | ") { it.text }
            assertThat(texts).contains(title)
            assertThat(texts).contains(description)
            val status = app.getString(
                when (NotificationChannels.stateOf(app, spec.id)) {
                    NotificationChannels.State.OFF -> R.string.ft_notifs_st_off
                    NotificationChannels.State.SILENT -> R.string.ft_notifs_st_silent
                    NotificationChannels.State.ON -> R.string.ft_notifs_st_on
                    NotificationChannels.State.ALERT -> R.string.ft_notifs_st_alert
                },
            )
            assertThat(texts).contains(status)
            for (layout in layoutsOf(status)) assertWithMessage("status \"$status\" is cut short").that(layout.isLineEllipsized(layout.lineCount - 1)).isFalse()
        }
        // The fixture really covers the long label.
        assertThat(NotificationChannels.stateOf(app, NotificationChannels.ALARM)).isEqualTo(NotificationChannels.State.ALERT)
    }

    @Test fun font100() = shot(1.0f, "font100")
    // Taller window, so the whole list is in the picture.
    @Config(qualifiers = "cs-rCZ-w360dp-h5600dp-xhdpi")
    @Test fun font150() = shot(1.5f, "font150")

    @Config(qualifiers = "cs-rCZ-w360dp-h5600dp-xhdpi")
    @Test fun font200() = shot(2.0f, "font200")
}
