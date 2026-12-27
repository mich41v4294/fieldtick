package app.fieldtick.readme.store

import java.awt.Font
import java.awt.font.TextAttribute
import java.io.File

/**
 * Roboto Flex 3.200 static instances cut by the `prepareStoreFonts` Gradle task (pinned, checksummed; never a system font, so
 * local and CI output are identical): headline (wght 640, wdth 96, opsz 36), body (wght 400, opsz 16), wordmark (wght 700,
 * wdth 94, opsz 72). Kerning and ligatures are on; headline tracking is slightly tight, as in the M3 Expressive type scale.
 */
internal class Fonts private constructor(private val headline: Font, private val body: Font, private val wordmark: Font) {
    private fun Font.styled(px: Float, tracking: Float): Font = deriveFont(
        mapOf(
            TextAttribute.SIZE to px,
            TextAttribute.KERNING to TextAttribute.KERNING_ON,
            TextAttribute.LIGATURES to TextAttribute.LIGATURES_ON,
            TextAttribute.TRACKING to tracking,
        ),
    )

    fun headline(px: Float): Font = headline.styled(px, -0.01f)
    fun regular(px: Float): Font = body.styled(px, 0f)
    fun wordmark(px: Float): Font = wordmark.styled(px, -0.015f)

    companion object {
        fun load(dir: File?): Fonts {
            requireNotNull(dir) { "--fonts <dir> is required (the storeAssets task passes build/store-fonts from prepareStoreFonts)" }
            fun f(name: String): Font {
                val file = File(dir, "RobotoFlex-$name.ttf")
                check(file.isFile) { "$file missing: run ./gradlew prepareStoreFonts" }
                return Font.createFont(Font.TRUETYPE_FONT, file)
            }
            return Fonts(f("Headline"), f("Body"), f("Wordmark"))
        }
    }
}
