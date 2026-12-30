package app.fieldtick.wear.ui

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * The watch faces are resource XML written by `wear-watchface/tools/gen_watchface.py`; they cannot read [WatchPalette]. This
 * test ties the generator's colour constants and both generated faces to the palette, so the face, tile, complications and app
 * show one colour per level.
 */
class WatchFaceColoursTest {
    private val root: File? = listOf(File("../wear-watchface"), File("wear-watchface")).firstOrNull { File(it, "tools/gen_watchface.py").isFile }

    private fun hex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

    private fun faceDir(): File = root ?: error("wear-watchface sources must sit next to the wear module")

    private fun generator(): String = File(faceDir(), "tools/gen_watchface.py").readText()

    private fun constants(src: String, name: String): List<String> {
        val line = Regex("^$name\\s*=\\s*(.*)$", RegexOption.MULTILINE).find(src)?.groupValues?.get(1)
            ?: error("$name not found in gen_watchface.py")
        return Regex("#[0-9A-Fa-f]{6}").findAll(line).map { it.value.uppercase() }.toList()
    }

    @Test
    fun `generator level colours equal the palette on black`() {
        val levels = constants(generator(), "LEVEL_COLOURS")
        assertThat(levels).hasSize(6)
        for (level in AlarmLevel.entries) assertWithMessage("$level").that(levels[level.ordinal]).isEqualTo(hex(WatchPalette.level(level)))
        assertThat(levels[5]).isEqualTo(hex(WatchPalette.NO_DATA))
    }

    @Test
    fun `generator gauge ramp and dose arc use the same colours`() {
        val src = generator()
        val expected = listOf(AlarmLevel.NONE, AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER).map { hex(WatchPalette.level(it)) }
        assertThat(constants(src, "RAMP")).isEqualTo(expected)
        assertThat(constants(src, "DOSE_BLUE")).containsExactly(hex(WatchPalette.ROCK))
    }

    @Test
    fun `generated faces carry every level colour`() {
        generator()
        val faces = listOf("analog", "digital").map { File(faceDir(), "src/$it/res/raw/watchface.xml") }
        for (face in faces) {
            assertWithMessage(face.path).that(face.isFile).isTrue()
            val xml = face.readText().uppercase()
            for (level in AlarmLevel.entries) assertWithMessage("${face.parentFile.parentFile.parentFile.name} $level").that(xml).contains(hex(WatchPalette.level(level)))
            assertThat(xml).contains(hex(WatchPalette.NO_DATA))
        }
    }
}
