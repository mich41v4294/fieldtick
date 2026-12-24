package app.fieldtick.sessions.card

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Size
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.export.ExportFind
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.fixtures.SyntheticPhotos
import app.fieldtick.sessions.ui.renderedFindCardLines
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FindCardRendererTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val cs = Locale.forLanguageTag("cs-CZ")

    private fun card(
        name: String = "Halda Jáchymov – šachta Svornost, smolinec s autunitem",
        dose: Double = 2.35,
        ratio: Double? = 14.2,
        locale: Locale = cs,
    ) = FindCard.build(
        ExportFind(
            name = name, wallMs = 1_798_100_000_000, lat = 50.37291, lon = 12.91864,
            doseRateMicroSvH = dose, cps = 182.0, ratio = ratio, device = "RC-110-000001",
        ),
        locale = locale, zone = prague, placeName = "Jáchymov", blurMeters = 500,
        labels = FindCard.Labels(ratioPattern = "×%s pozadí"),
        firmware = "4.15",
        transport = "BLE",
    )

    private val style = FindCardStyle(levelLabel = "Zvýšené", rockLine = "Kámen 1,84 ± 0,06 µSv/h netto · ustáleno", observerLine = "Naměřil Alex")

    @Test fun accessibilityDescriptionIncludesEveryPaintedLineInReadingOrder() {
        val card = card()
        val lines = renderedFindCardLines(card, style)
        assertThat(lines).contains("Zvýšené")
        assertThat(lines).contains(style.rockLine)
        assertThat(lines).contains(style.observerLine)
        assertThat(lines.indexOf("Zvýšené")).isLessThan(lines.indexOf(card.title))
        assertThat(lines.indexOf(card.footer)).isLessThan(lines.indexOf(card.title))
        assertThat(lines.indexOf(card.title)).isLessThan(lines.indexOf(style.rockLine))
        assertThat(lines.indexOf(style.rockLine)).isLessThan(lines.indexOf(style.observerLine))
        assertThat(renderedFindCardLines(card, style.copy(showWordmark = false))).doesNotContain(card.footer)
    }

    @Test fun rendersPortraitWithPhoto() {
        val photo = SyntheticPhotos.rock(1600, 1200, seed = 3)
        val bmp = renderFindCard(photo, card(), style)
        save(bmp, "card_photo_portrait")
        assertThat(bmp.width).isEqualTo(1080)
        assertThat(bmp.height).isEqualTo(1350)
        // The level stripe at the very bottom carries the level colour (WARNING for ×14).
        assertClose(bmp.getPixel(540, 1345), LevelColors.of(AlarmLevel.WARNING).toArgb())
        // The bottom scrim darkens the photo strongly near the bottom (away from text).
        val scrim = bmp.getPixel(1060, 1300)
        assertThat(luma(scrim)).isLessThan(60.0)
        // The top of the photo stays bright-ish (photo visible, not a flat background).
        assertThat(luma(bmp.getPixel(540, 500))).isGreaterThan(40.0)
    }

    @Test fun rendersWithoutPhotoUsingPattern() {
        val bmp = renderFindCard(null, card(dose = 0.42, ratio = 3.4), style.copy(levelLabel = "Zajímavé", rockLine = null))
        save(bmp, "card_nophoto_portrait")
        assertThat(bmp.width).isEqualTo(1080)
        assertThat(bmp.height).isEqualTo(1350)
        assertClose(bmp.getPixel(10, 1346), LevelColors.of(AlarmLevel.NOTICE).toArgb())
        // Pattern background is not uniform: the glow region differs from a corner.
        assertThat(abs(luma(bmp.getPixel(756, 405)) - luma(bmp.getPixel(5, 700)))).isGreaterThan(10.0)
    }

    @Test fun rendersSquareAndStoryAndSmallPreview() {
        val photo = SyntheticPhotos.rock(900, 1400, seed = 9, scene = SyntheticPhotos.Scene.MEADOW)
        val sq = renderFindCard(photo, card(locale = Locale.UK), FindCardStyle(levelLabel = "High"), FindCardFormat.SQUARE.size)
        save(sq, "card_photo_square")
        assertThat(sq.width).isEqualTo(1080); assertThat(sq.height).isEqualTo(1080)
        val story = renderFindCard(photo, card(), style, FindCardFormat.STORY.size)
        save(story, "card_photo_story")
        assertThat(story.height).isEqualTo(1920)
        val small = renderFindCard(photo, card(), style, Size(270, 338))
        assertThat(small.width).isEqualTo(270)
    }

    /** Small curated references of the card (committed under screenshots/) when recording. */
    @Test fun curatedCards() {
        if (System.getProperty("roborazzi.test.record") != "true") return
        val photo = SyntheticPhotos.rock(1600, 1200, seed = 3)
        val dir = File("screenshots").apply { mkdirs() }
        val small = Size(432, 540)
        File(dir, "find_card_photo.png").outputStream().use { renderFindCard(photo, card(), style, small).compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "find_card_no_photo.png").outputStream().use {
            renderFindCard(null, card(dose = 0.42, ratio = 3.4), style.copy(levelLabel = "Zvýšené", rockLine = null), small).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun survivesExtremeContent() {
        val long = card(name = "Velmi dlouhý název nálezu ".repeat(8), dose = 123456.0, ratio = 999.0)
        val bmp = renderFindCard(null, long.copy(place = "x".repeat(300), unit = "µSv/h"), FindCardStyle(levelLabel = "Nebezpečí"))
        save(bmp, "card_extreme")
        assertThat(bmp.width).isEqualTo(1080)
        val minimal = FindCard("", "0", "µSv/h", null, null, null, "", null, AlarmLevel.NONE, "")
        renderFindCard(null, minimal, FindCardStyle(showWordmark = false, pattern = false))
    }

    private fun luma(c: Int) = 0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)

    private fun assertClose(actual: Int, expected: Int, tol: Int = 6) {
        assertThat(abs(Color.red(actual) - Color.red(expected))).isAtMost(tol)
        assertThat(abs(Color.green(actual) - Color.green(expected))).isAtMost(tol)
        assertThat(abs(Color.blue(actual) - Color.blue(expected))).isAtMost(tol)
    }

    private fun save(bmp: Bitmap, name: String) {
        val dir = File("build/outputs/roborazzi/cards").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
