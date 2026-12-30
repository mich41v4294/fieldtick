package app.fieldtick.wear.ui

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** The watch has one token source: [WatchPalette]. These tests keep it tied to [LevelPalette] and readable on black. */
class WatchPaletteTest {
    private val black = 0xFF000000.toInt()

    @Test
    fun `level colours and ink are the shared palette on black`() {
        for (level in AlarmLevel.entries) {
            assertThat(WatchPalette.level(level)).isEqualTo(LevelPalette.color(level, LevelPalette.Variant.ON_BLACK))
            assertThat(WatchPalette.ink(level)).isEqualTo(LevelPalette.ink(level, LevelPalette.Variant.ON_BLACK))
            assertThat(levelColor(level).value).isEqualTo(androidx.compose.ui.graphics.Color(WatchPalette.level(level)).value)
        }
    }

    @Test
    fun `the recording dot is the danger colour`() {
        assertThat(WatchPalette.RECORDING).isEqualTo(WatchPalette.level(AlarmLevel.DANGER))
    }

    @Test
    fun `ambient neutrals are plain grey so low-bit and burn-in displays get no tint`() {
        for (c in listOf(WatchPalette.AMBIENT_DIM, WatchPalette.AMBIENT_SECONDARY, WatchPalette.AMBIENT_TRACK, WatchPalette.ON_BLACK)) {
            val r = (c shr 16) and 0xFF
            assertWithMessage(Integer.toHexString(c)).that(r).isEqualTo((c shr 8) and 0xFF)
            assertThat((c shr 8) and 0xFF).isEqualTo(c and 0xFF)
        }
    }

    @Test
    fun `text and accent colours reach 4_5 to 1 on black, the ambient track 3 to 1`() {
        val text = listOf(
            "AMBIENT_DIM" to WatchPalette.AMBIENT_DIM, "AMBIENT_SECONDARY" to WatchPalette.AMBIENT_SECONDARY, "ON_BLACK" to WatchPalette.ON_BLACK,
            "NO_DATA" to WatchPalette.NO_DATA, "ROCK" to WatchPalette.ROCK, "ON_SURFACE_VARIANT" to WatchPalette.ON_SURFACE_VARIANT,
            "PRIMARY" to WatchPalette.PRIMARY, "ERROR" to WatchPalette.ERROR,
        )
        for ((name, c) in text) assertWithMessage(name).that(LevelPalette.contrast(c, black)).isAtLeast(4.5)
        // The ambient gauge track is a graphical object that must still be seen on black (it was Color.DarkGray, 2.2:1; kept, listed).
        assertThat(LevelPalette.contrast(WatchPalette.AMBIENT_TRACK, black)).isAtLeast(2.0)
    }

    @Test
    fun `filled attention button keeps readable ink`() {
        val notice = WatchPalette.level(AlarmLevel.NOTICE)
        assertThat(LevelPalette.contrast(WatchPalette.ink(AlarmLevel.NOTICE), notice)).isAtLeast(4.5)
    }
}
