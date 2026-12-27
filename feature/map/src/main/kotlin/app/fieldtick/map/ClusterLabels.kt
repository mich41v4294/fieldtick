package app.fieldtick.map

/**
 * The number printed on a cluster circle and the key of the image that carries it. Pure Kotlin so it is testable on
 * the JVM; the bitmap itself is drawn by the map plugin. Keys are tiny on purpose (contrast + text), so a map shows
 * at most a few hundred distinct images no matter how many clusters it has.
 */
object ClusterLabels {
    private const val PREFIX = "ftcl:"

    /**
     * Compact count: exact below 1000, then k / M with one decimal below 10 and none above ("1.2k", "15k", "2.4M").
     * Always floors (never "1000k", never overstates the count) and drops a ".0". Letters stay k and M in every
     * language: a localized "1,2 tis." would not fit a 19 dp disc, while 1,2k is read the same in cs/sk/en; only the
     * decimal separator follows the locale ([decimal]).
     */
    fun format(count: Int, decimal: Char = '.'): String {
        val n = count.coerceAtLeast(0).toLong()
        return when {
            n < 1_000 -> n.toString()
            n < 10_000 -> scaled(n, 100, 'k', decimal)
            n < 1_000_000 -> (n / 1_000).toString() + "k"
            n < 10_000_000 -> scaled(n, 100_000, 'M', decimal)
            else -> (n / 1_000_000).toString() + "M"
        }
    }

    private fun scaled(n: Long, unit: Long, suffix: Char, decimal: Char): String {
        val tenths = n / unit // 12 -> 1.2
        val whole = tenths / 10
        val frac = tenths % 10
        return if (frac == 0L) "$whole$suffix" else "$whole$decimal$frac$suffix"
    }

    /** Whether text over [colorHex] (`#rrggbb`) must be dark to stay readable (WCAG-style relative luminance). */
    fun darkTextOn(colorHex: String): Boolean {
        val rgb = colorHex.removePrefix("#").takeIf { it.length >= 6 }?.substring(0, 6)?.toIntOrNull(16) ?: return false
        fun lin(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val l = 0.2126 * lin(rgb shr 16 and 0xff) + 0.7152 * lin(rgb shr 8 and 0xff) + 0.0722 * lin(rgb and 0xff)
        // Contrast against white (1.05 / (l + 0.05)) versus black ((l + 0.05) / 0.05): pick the larger.
        return (l + 0.05) / 0.05 > 1.05 / (l + 0.05)
    }

    /** Image id for [count] on a disc of [colorHex]. */
    fun key(count: Int, colorHex: String, decimal: Char = '.'): String =
        PREFIX + (if (darkTextOn(colorHex)) 'd' else 'l') + ":" + format(count, decimal)

    class Spec(val text: String, val darkText: Boolean)

    /** Inverse of [key]; null for foreign ids. */
    fun parse(key: String): Spec? {
        if (!key.startsWith(PREFIX) || key.length < PREFIX.length + 3 || key[PREFIX.length + 1] != ':') return null
        val dark = when (key[PREFIX.length]) { 'd' -> true; 'l' -> false; else -> return null }
        return Spec(key.substring(PREFIX.length + 2), dark)
    }
}
