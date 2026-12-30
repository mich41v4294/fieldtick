package app.fieldtick.codec

import java.math.BigDecimal
import java.math.RoundingMode

/** Locale-independent number text for machine formats. */
object NumberText {
    /**
     * [value] rounded half-up to at most [maxDecimals] fractional digits, without trailing zeros, never in exponent notation and never `-0`
     * (`3.10` becomes `3.1`, `3.00` becomes `3`). @throws IllegalArgumentException for NaN and infinities.
     */
    fun decimal(value: Double, maxDecimals: Int): String {
        require(value.isFinite()) { "Cannot format non-finite value $value" }
        require(maxDecimals >= 0) { "maxDecimals must be >= 0" }
        val bd = BigDecimal.valueOf(value).setScale(maxDecimals, RoundingMode.HALF_UP)
        if (bd.signum() == 0) return "0"
        return bd.stripTrailingZeros().toPlainString()
    }
}
