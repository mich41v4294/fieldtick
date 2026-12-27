package app.fieldtick.sessions.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.sessions.model.GroupShareLines
import app.fieldtick.sessions.model.TripShareOptions
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * "Share trip…" of a group outing's walk: with rounded positions (wider sharing) the group switch says that friends' data follows
 * their consent, and the line names who is included and who is left out. Renders go to `build/group-fix-r1/` (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h1600dp-xxhdpi")
class TripShareGroupHintTest {
    @get:Rule val compose = createComposeRule()

    private val lines = GroupShareLines(includedOthers = listOf("Jana"), leftOut = listOf("Petr"), leftOutFinds = 2)
    private var chosen: TripShareOptions? = null

    private fun show(dark: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            ShotFrame(dark = dark, fontScale = fontScale) {
                TripShareContent(1, "Sunday walk", "Alex", onConfirm = { chosen = it }, groupPeople = 3, groupPublicLines = lines)
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun exactPositionsAreForFriendsAndRoundedOnesFollowConsent() {
        show()
        compose.onNodeWithText("For your friends only", substring = true).assertExists()
        compose.onNodeWithText("Included:", substring = true).assertDoesNotExist()
        save("trip_share_group_exact_light")
        compose.onNodeWithText("About 100", substring = true).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rounded positions are for wider sharing", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("For your friends only", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Included: you, Jana · Left out: Petr (hasn’t allowed public sharing) · 2 friend finds left out (not marked as shareable)").assertExists()
        save("trip_share_group_rounded_light")
        compose.onNodeWithText("Share").performScrollTo().performClick()
        assertThat(chosen!!.includeGroup).isTrue()
        assertThat(chosen!!.roundMeters).isEqualTo(TripShareOptions.ROUNDED_METERS)
    }

    @Test fun switchingTheGroupOffHidesTheLine() {
        show()
        compose.onNodeWithText("About 100", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Include the group’s tracks and finds").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Included:", substring = true).assertDoesNotExist()
    }

    @Test fun czechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night")
        show(dark = true, fontScale = 1.5f)
        compose.onNodeWithText("Asi 100", substring = true).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Zahrnout stopy a nálezy skupiny").performScrollTo().assertExists()
        save("trip_share_group_rounded_cs_dark_font15")
    }
}
