package app.fieldtick.community.data

import java.util.Locale

/**
 * Normalises the dose-rate units found in community data to µSv/h.
 *
 * Žhavá místa treats everything as µSv/h (marker tooltips hard-code it and `unit` defaults to
 * "µSv/h"), but the database has a unit foreign key and its ČGS layer converts µR/h × 0.01, so other
 * units can appear. Conversions (gamma, H*(10) ≈ air kerma):
 * - Sv-family: exact SI prefixes.
 * - Gy-family: 1 Gy ≈ 1 Sv for gamma (approximation, as every survey meter does).
 * - R-family: 1 R ≈ 0.01 Sv (the same factor their ČGS layer and RadiaCode use).
 * - rem-family: 1 rem = 0.01 Sv.
 * - cps / cpm: detector-dependent, so **not** converted (shown raw).
 */
object DoseUnits {
    const val MICRO_SV_H = "µSv/h"

    private data class Unit(val canonical: String, val toMicroSvH: Double?)

    /** Canonical spelling → factor to µSv/h. */
    private val table: Map<String, Unit> = buildMap {
        fun add(canonical: String, factor: Double?, vararg aliases: String) {
            val u = Unit(canonical, factor)
            put(key(canonical), u)
            for (a in aliases) put(key(a), u)
        }
        add("Sv/h", 1e6)
        add("mSv/h", 1e3)
        add(MICRO_SV_H, 1.0, "uSv/h", "μSv/h", "microSv/h", "µSv", "uSv", "μSv", "usvh", "µSv/hod", "µSv/hr")
        add("nSv/h", 1e-3, "nSv")
        add("Gy/h", 1e6)
        add("mGy/h", 1e3)
        add("µGy/h", 1.0, "uGy/h", "μGy/h")
        add("nGy/h", 1e-3)
        add("R/h", 1e4)
        add("mR/h", 10.0)
        add("µR/h", 0.01, "uR/h", "μR/h")
        add("mrem/h", 10.0)
        add("µrem/h", 0.01, "urem/h", "μrem/h")
        add("cps", null, "CPS", "c/s", "pulses/s")
        add("cpm", null, "CPM", "c/min")
    }

    /** Lower-case, Greek mu → micro sign, spaces and "hod"/"hr" suffix normalised. */
    private fun key(raw: String): String = raw.trim()
        .replace('μ', 'µ')
        .replace(" ", "")
        .lowercase(Locale.ROOT)

    /** Canonical unit spelling (unknown units are returned trimmed). Blank → µSv/h. */
    fun canonical(raw: String?): String {
        if (raw.isNullOrBlank()) return MICRO_SV_H
        return table[key(raw)]?.canonical ?: raw.trim()
    }

    /** Factor to µSv/h, or null when not convertible / unknown. Blank → 1 (their default). */
    fun factor(raw: String?): Double? {
        if (raw.isNullOrBlank()) return 1.0
        return table[key(raw)]?.toMicroSvH
    }

    fun reading(value: Double, rawUnit: String?): Reading {
        val f = factor(rawUnit)
        return Reading(value, canonical(rawUnit), f?.let { value * it }?.takeIf { it.isFinite() })
    }
}
