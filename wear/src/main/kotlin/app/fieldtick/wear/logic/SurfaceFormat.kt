package app.fieldtick.wear.logic

import java.util.Locale

/** A number and its unit, kept apart so surfaces can lay them out (value big, unit as a title). */
data class Quantity(val value: String, val unit: String) {
    override fun toString(): String = "$value $unit"
}

/** Text for the tile and complications. Pure and locale-aware (cs/sk use a decimal comma). */
object SurfaceFormat {
    /**
     * Display units use the upright Greek mu U+03BC: the micro sign U+00B5 renders slanted in Roboto (it looks like an
     * italic µ). Stored and exported data keep U+00B5; this is the one place the watch converts for display.
     */
    const val UNIT_RATE = "\u03BCSv/h"
    const val UNIT_MRATE = "mSv/h"
    const val UNIT_SVRATE = "Sv/h"
    const val UNIT_CPS = "cps"
    const val UNIT_USV = "\u03BCSv"
    const val UNIT_MSV = "mSv"
    const val UNIT_SV = "Sv"

    /** Any text for display on the watch: U+00B5 (micro sign) becomes the upright U+03BC (also phone-sent alarm texts). */
    fun display(s: String): String = s.replace('\u00B5', '\u03BC')

    /** Dose rate, unit-aware and at most three significant digits: µSv/h below 999.5, then mSv/h, then Sv/h (never "k"). */
    fun rate(v: Float, locale: Locale = Locale.getDefault()): Quantity = when {
        !v.isFinite() || v < 0f -> Quantity(Fmt.sig3(Float.NaN, locale), UNIT_RATE)
        v < 999.5f -> Quantity(Fmt.sig3(v, locale), UNIT_RATE)
        v < 999_500f -> Quantity(Fmt.sig3(v.toDouble() / 1000.0, locale), UNIT_MRATE)
        else -> Quantity(Fmt.sig3(v.toDouble() / 1_000_000.0, locale), UNIT_SVRATE)
    }

    /** The hero quantity in the wearer's chosen unit (µSv/h by default, cps if switched in the watch app). */
    fun hero(m: SurfaceModel, locale: Locale = Locale.getDefault()): Quantity =
        if (m.heroCps) Quantity(Fmt.cps(m.cps, locale), UNIT_CPS) else rate(m.doseRate, locale)

    /** The other unit. */
    fun secondary(m: SurfaceModel, locale: Locale = Locale.getDefault()): Quantity =
        if (m.heroCps) rate(m.doseRate, locale) else Quantity(Fmt.cps(m.cps, locale), UNIT_CPS)

    /** "0.124 µSv/h · 21.3 cps" (hero first). */
    fun rateLine(m: SurfaceModel, locale: Locale = Locale.getDefault()): String = "${hero(m, locale)} · ${secondary(m, locale)}"

    /** cps with its statistical error, "21.3 cps ±8%". */
    fun cpsWithError(m: SurfaceModel, locale: Locale = Locale.getDefault()): String {
        val err = Fmt.errPct(m.cpsErrPct)
        return "${Fmt.cps(m.cps, locale)} $UNIT_CPS" + if (err.isEmpty()) "" else " $err"
    }

    /** Accumulated dose, unit-aware and at most three significant digits: µSv below 999.5, then mSv, then Sv. */
    fun dose(v: Float, locale: Locale = Locale.getDefault()): Quantity = when {
        !v.isFinite() || v < 0f -> Quantity(Fmt.dose(Float.NaN, locale), UNIT_USV)
        v < 999.5f -> Quantity(Fmt.dose(v, locale), UNIT_USV)
        v < 999_500f -> Quantity(Fmt.sig3(v.toDouble() / 1000.0, locale), UNIT_MSV)
        else -> Quantity(Fmt.sig3(v.toDouble() / 1_000_000.0, locale), UNIT_SV)
    }

    /** A value fits a complication slot when it is at most five characters (three significant digits). */
    fun fitsShortText(s: String): Boolean = s.length <= 5
}
