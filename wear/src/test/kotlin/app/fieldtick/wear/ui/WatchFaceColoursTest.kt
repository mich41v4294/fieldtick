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
    private val root: File? = listOf(File("../wear-watchface"), File("wear-watchface")).firstOrNull { File(it, "tools/wf/common.py").isFile }

    /** Every flavour of the faces module: a new face is covered by these tests without being listed here. */
    private val FACES: List<String> by lazy {
        val gradle = File(faceDir(), "build.gradle.kts").readText()
        Regex("create\\(\"([a-z]+)\"\\)").findAll(gradle.substringAfter("productFlavors {").substringBefore("\n    }")).map { it.groupValues[1] }.toList()
    }

    /**
     * Faces whose alarm status is quiet text (a dim word while normal or without data, a level colour only for a real alarm), so the
     * NONE and NO_DATA colours do not appear as level colours in their XML. Every other face shows all six level colours.
     */
    private val QUIET_STATUS_FACES = setOf("analog", "classic", "minimal", "tactical", "digital")

    private fun hex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

    private fun faceDir(): File = root ?: error("wear-watchface sources must sit next to the wear module")

    private fun generator(): String = File(faceDir(), "tools/wf/common.py").readText()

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
        val faces = FACES.map { File(faceDir(), "src/$it/res/raw/watchface.xml") }
        for (face in faces) {
            assertWithMessage(face.path).that(face.isFile).isTrue()
            val xml = face.readText().uppercase()
            val name = face.parentFile.parentFile.parentFile.name
            val quiet = name in QUIET_STATUS_FACES
            for (level in AlarmLevel.entries) {
                if (quiet && level == AlarmLevel.NONE) continue
                assertWithMessage("$name $level").that(xml).contains(hex(WatchPalette.level(level)))
            }
            if (!quiet) assertThat(xml).contains(hex(WatchPalette.NO_DATA))
        }
    }

    private fun luminance(rgb: String): Double {
        fun lin(c: Int) = (c / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        val v = rgb.removePrefix("#").takeLast(6)
        return 0.2126 * lin(v.substring(0, 2).toInt(16)) + 0.7152 * lin(v.substring(2, 4).toInt(16)) + 0.0722 * lin(v.substring(4, 6).toInt(16))
    }

    private fun themes(): Map<String, List<String>> {
        val body = Regex("^THEMES = \\{(.*?)^\\}", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)).find(generator())?.groupValues?.get(1)
            ?: error("THEMES not found in gen_watchface.py")
        return Regex("\"(\\w+)\": \\[([^\\]]*)\\]").findAll(body).associate { m ->
            m.groupValues[1] to Regex("#[0-9A-Fa-f]{6,8}").findAll(m.groupValues[2]).map { it.value.uppercase() }.toList()
        }
    }

    @Test
    fun `night themes are low blue and their text reads on black`() {
        val themes = themes()
        assertThat(themes.keys).containsAtLeast("day", "night_red", "night_amber")
        for (id in listOf("night_red", "night_amber")) {
            val colours = themes.getValue(id)
            // Slots: 0 time, 1 label, 2 hour tick, 3 minute tick, 4 accent (hand, date, dim and seconds are aliases of these).
            assertThat(colours).hasSize(5)
            for (slot in 0..4) {
                val c = colours[slot].removePrefix("#")
                val r = c.substring(0, 2).toInt(16)
                val g = c.substring(2, 4).toInt(16)
                val b = c.substring(4, 6).toInt(16)
                assertWithMessage("$id slot $slot blue channel").that(b).isAtMost(maxOf(r, g) / 3)
            }
            for (slot in listOf(0, 1)) {
                assertWithMessage("$id slot $slot contrast on black").that((luminance(colours[slot]) + 0.05) / 0.05).isAtLeast(4.5)
            }
        }
    }

    @Test
    fun `no colour option has more than five colours`() {
        // The Watch Face Format validator rejects a ColorOption with more than 5 colours (userStyleColorOptionType).
        for (face in FACES) {
            val xml = File(faceDir(), "src/$face/res/raw/watchface.xml").readText()
            val options = Regex("<ColorOption id=\"(\\w+)\"[^>]*colors=\"([^\"]+)\"").findAll(xml).toList()
            assertWithMessage("$face colour options").that(options).isNotEmpty()
            for (o in options) assertWithMessage("$face ${o.groupValues[1]}").that(o.groupValues[2].trim().split(Regex("\\s+")).size).isAtMost(5)
        }
        for ((id, colours) in themes()) assertWithMessage("generator theme $id").that(colours.size).isAtMost(5)
    }

    @Test
    fun `every face has the theme and background configuration and the same options`() {
        generator()
        for (face in FACES) {
            val xml = File(faceDir(), "src/$face/res/raw/watchface.xml").readText()
            assertWithMessage(face).that(xml).contains("<ColorConfiguration id=\"theme\"")
            // The default theme may be face specific (tactical starts in olive); it only has to be one of the options.
            val default = Regex("<ColorConfiguration id=\"theme\"[^>]*defaultValue=\"(\\w+)\"").find(xml)?.groupValues?.get(1)
            val ids = Regex("<ColorOption id=\"(\\w+)\"").findAll(xml).map { it.groupValues[1] }.toList()
            assertWithMessage("$face default theme").that(ids).contains(default)
            assertWithMessage(face).that(xml).contains("<ListConfiguration id=\"background\" displayName")
            for (bg in listOf("black", "graphite", "glow", "navy", "forest", "sunburst")) {
                assertWithMessage("$face $bg").that(Regex("<ListOption id=\"$bg\"").findAll(xml).count()).isEqualTo(2)
            }
            for (id in themes().keys) assertThat(xml).contains("<ColorOption id=\"$id\"")
            // Theme colours are referenced, never baked in: the time/label colour slots are used.
            assertThat(xml).contains("[CONFIGURATION.theme.0]")
        }
    }

    @Test
    fun `faces are well formed, have a preview and strings in all three languages`() {
        generator()
        val docBuilder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (face in FACES) {
            val base = File(faceDir(), "src/$face")
            docBuilder.parse(File(base, "res/raw/watchface.xml"))
            assertWithMessage("$face preview").that(File(base, "res/drawable-nodpi/preview.png").isFile).isTrue()
            for (values in listOf("values", "values-cs", "values-sk")) {
                assertWithMessage("$face $values name").that(File(base, "res/$values/strings.xml").readText()).contains("watch_face_name")
            }
        }
        val slotStrings = listOf("values", "values-cs", "values-sk").map { File(faceDir(), "src/main/res/$it/strings_slots.xml").readText() }
        val keys = slotStrings.map { xml -> Regex("name=\"(\\w+)\"").findAll(xml).map { it.groupValues[1] }.toSet() }
        assertThat(keys[1]).isEqualTo(keys[0])
        assertThat(keys[2]).isEqualTo(keys[0])
        for (key in listOf("config_theme", "theme_day", "theme_night_red", "theme_night_amber", "bg_sunburst") + themes().keys.map { "theme_$it" }) assertThat(keys[0]).contains(key)
    }
}
