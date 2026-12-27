package app.fieldtick.readme.store

import java.awt.Color
import java.io.File

/**
 * The app's own colour tokens. They are read from the source of `FieldTickPalettes` (core/designsystem Theme.kt),
 * so the store images always use the shipped brand scheme and can never drift from it.
 */
internal class Scheme(private val tokens: Map<String, Color>) {
    operator fun get(name: String): Color = tokens[name] ?: error("colour token '$name' not found in FieldTickPalettes")

    companion object {
        fun load(themeKt: File): Pair<Scheme, Scheme> {
            val src = themeKt.readText()
            fun block(start: String): Scheme {
                val from = src.indexOf(start).also { require(it >= 0) { "FieldTickPalettes: '$start' not found in $themeKt" } }
                val end = src.indexOf("\n    )", from)
                val body = src.substring(from, end)
                val map = Regex("(\\w+)\\s*=\\s*Color\\(0x([0-9A-Fa-f]{8})\\)").findAll(body)
                    .associate { it.groupValues[1] to Color(it.groupValues[2].toLong(16).toInt(), true) }
                return Scheme(map)
            }
            return block("val light: ColorScheme") to block("val dark: ColorScheme")
        }
    }
}
