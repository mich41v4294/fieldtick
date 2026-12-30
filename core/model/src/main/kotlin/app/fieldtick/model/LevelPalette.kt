package app.fieldtick.model

/**
 * The one table of alarm-level colours (ARGB ints, no Android or Compose dependency) that the phone UI, widget, car screen,
 * Android Auto, watch app, tile and notifications all read. A level colour is a graphical object and never the only carrier of
 * meaning (labels, icons and shapes stay), but it still has to be seen: every colour keeps at least 3:1 against the surfaces of
 * its [Variant]; [ink] (text and icons on a filled level colour) keeps at least 4.5:1. `LevelPaletteContrastTest` enforces both.
 */
object LevelPalette {
    /** Which background the colour is drawn on. */
    enum class Variant {
        /** Light app surfaces, sunlight scheme, widget by day. */
        LIGHT,

        /** Dark app surfaces (about `#10140F`), widget by night. */
        DARK,

        /** Pure black: watch, always-on display, car night. */
        ON_BLACK,
    }

    private val light = intArrayOf(0xFF2E7D5B.toInt(), 0xFFBA6B00.toInt(), 0xFFCF3F10.toInt(), 0xFFB71C1C.toInt(), 0xFF6A1B9A.toInt())
    private val dark = intArrayOf(0xFF66BB9A.toInt(), 0xFFFFB74D.toInt(), 0xFFFF8A65.toInt(), 0xFFEF5350.toInt(), 0xFFCE93D8.toInt())
    private val onBlack = intArrayOf(0xFF3DDC97.toInt(), 0xFFFFC531.toInt(), 0xFFFF8A3D.toInt(), 0xFFFF4040.toInt(), 0xFFC9A0FF.toInt())

    const val INK_DARK: Int = 0xFF101010.toInt()
    const val INK_LIGHT: Int = 0xFFFFFFFF.toInt()

    /** Level colour for lines, icons, dots and fills on a [variant] surface. */
    fun color(level: AlarmLevel, variant: Variant): Int = when (variant) {
        Variant.LIGHT -> light
        Variant.DARK -> dark
        Variant.ON_BLACK -> onBlack
    }[level.ordinal]

    /** Text or icon colour on a background filled with [color] ([INK_DARK] or [INK_LIGHT], whichever contrasts more). */
    fun ink(level: AlarmLevel, variant: Variant): Int = inkOn(color(level, variant))

    fun inkOn(background: Int): Int =
        if (contrast(INK_DARK, background) >= contrast(INK_LIGHT, background)) INK_DARK else INK_LIGHT

    /** WCAG 2.x contrast ratio of two opaque ARGB colours. */
    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    /** WCAG relative luminance of an opaque ARGB colour. */
    fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
