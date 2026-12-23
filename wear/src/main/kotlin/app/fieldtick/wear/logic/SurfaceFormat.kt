package app.fieldtick.wear.logic

import java.util.Locale

/** A number and its unit, kept apart so surfaces can lay them out (value big, unit as a title). */
data class Quantity(val value: String, val unit: String) {
    override fun toString(): String = "$value $unit"
}

/** Text for the tile and complications. Pure and locale-aware (cs/sk use a decimal comma). */
object SurfaceFormat {
    const val UNIT_RATE = "µSv/h"
    const val UNIT_CPS = "cps"
    const val UNIT_USV = "µSv"
    const val UNIT_MSV = "mSv"

    /** The hero quantity in the wearer's chosen unit (µSv/h by default, cps if switched in the watch app). */
    fun hero(m: SurfaceModel, locale: Locale = Locale.getDefault()): Quantity =
        if (m.heroCps) Quantity(Fmt.cps(m.cps, locale), UNIT_CPS) else Quantity(Fmt.doseRate(m.doseRate, locale), UNIT_RATE)

    /** The other unit. */
    fun secondary(m: SurfaceModel, locale: Locale = Locale.getDefault()): Quantity =
        if (m.heroCps) Quantity(Fmt.doseRate(m.doseRate, locale), UNIT_RATE) else Quantity(Fmt.cps(m.cps, locale), UNIT_CPS)

    /** "0.124 µSv/h · 21.3 cps" (hero first). */
    fun rateLine(m: SurfaceModel, locale: Locale = Locale.getDefault()): String = "${hero(m, locale)} · ${secondary(m, locale)}"

    /** cps with its statistical error, "21.3 cps ±8%". */
    fun cpsWithError(m: SurfaceModel, locale: Locale = Locale.getDefault()): String {
        val err = Fmt.errPct(m.cpsErrPct)
        return "${Fmt.cps(m.cps, locale)} $UNIT_CPS" + if (err.isEmpty()) "" else " $err"
    }

    /** Accumulated dose: µSv below 1000 µSv, mSv above (the detector's lifetime counter gets there). */
    fun dose(v: Float, locale: Locale = Locale.getDefault()): Quantity = when {
        !v.isFinite() || v < 0f -> Quantity(Fmt.dose(Float.NaN, locale), UNIT_USV)
        v < 1000f -> Quantity(Fmt.dose(v, locale), UNIT_USV)
        else -> Quantity(Fmt.dose(v / 1000f, locale), UNIT_MSV)
    }

    /** Short text for a 7-character complication slot. */
    fun fitsShortText(s: String): Boolean = s.length <= 7
}
