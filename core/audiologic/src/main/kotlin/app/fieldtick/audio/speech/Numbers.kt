package app.fieldtick.audio.speech

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * A non-negative number rounded for speech: an integer part plus the fractional *digits*
 * as written (leading zeros matter: 0.05 has `fraction = "05"`).
 */
data class SpokenNumber(val integer: Long, val fraction: String = "") {
    init {
        require(integer >= 0) { "negative" }
        require(fraction.all { it in '0'..'9' }) { "fraction must be digits" }
    }

    val isInteger: Boolean get() = fraction.isEmpty()

    override fun toString(): String = if (isInteger) "$integer" else "$integer.$fraction"

    companion object {
        /**
         * Rounds [value] to [significant] significant digits (default 2), which is what a
         * listener can take in: 0.0853 → 0.085, 0.254 → 0.25, 2.47 → 2.5, 25.3 → 25, 156 → 160.
         * Trailing zeros are dropped (1.0 → 1). Negative and non-finite values become 0.
         */
        fun of(value: Double, significant: Int = 2): SpokenNumber {
            if (!value.isFinite() || value <= 0.0) return SpokenNumber(0)
            val bd = BigDecimal(abs(value)).round(MathContext(significant, RoundingMode.HALF_UP))
                .stripTrailingZeros()
            val plain = bd.toPlainString()
            val dot = plain.indexOf('.')
            return if (dot < 0) SpokenNumber(plain.toLong()) else
                SpokenNumber(plain.substring(0, dot).toLong(), plain.substring(dot + 1))
        }

        /** Rounds to the nearest integer (battery %, seconds, σ). */
        fun integer(value: Double): SpokenNumber =
            if (!value.isFinite() || value <= 0.0) SpokenNumber(0) else SpokenNumber(value.roundToLong())
    }
}

/** Grammatical gender for languages whose numerals agree with the noun (cs, sk). */
enum class Gender { MASCULINE, FEMININE, NEUTER }

/**
 * Plural category of a spoken quantity. Czech and Slovak use all four; English uses
 * ONE and MANY (decimals take the plural).
 */
enum class PluralCategory {
    /** exactly 1 */
    ONE,
    /** 2, 3, 4 */
    FEW,
    /** 0, 5+ */
    MANY,
    /** any number with a fractional part ("0,25 mikrosievertu": genitive singular in cs/sk) */
    DECIMAL;

    companion object {
        fun of(n: SpokenNumber): PluralCategory = when {
            !n.isInteger -> DECIMAL
            n.integer == 1L -> ONE
            n.integer in 2L..4L -> FEW
            else -> MANY
        }
    }
}

/** The four forms of a noun phrase, selected by [PluralCategory]. */
data class NounForms(val one: String, val few: String, val many: String, val decimal: String) {
    fun forNumber(n: SpokenNumber): String = when (PluralCategory.of(n)) {
        PluralCategory.ONE -> one
        PluralCategory.FEW -> few
        PluralCategory.MANY -> many
        PluralCategory.DECIMAL -> decimal
    }

    companion object {
        /** A noun that never changes (e.g. "sigma"). */
        fun invariant(s: String) = NounForms(s, s, s, s)
    }
}

/** Turns numbers into words for one language. Implementations are stateless and thread-safe. */
interface NumberSpeller {
    /** Speaks a non-negative integer, with the numeral agreeing with [gender] where relevant. */
    fun integer(n: Long, gender: Gender = Gender.MASCULINE): String

    /** Speaks a [SpokenNumber], including the decimal separator wording. */
    fun number(n: SpokenNumber, gender: Gender = Gender.MASCULINE): String
}

/** English: "zero point two five", "one hundred twenty", "two thousand five hundred". */
object EnglishNumbers : NumberSpeller {
    private val small = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    override fun integer(n: Long, gender: Gender): String = when {
        n < 0 -> "minus " + integer(-n, gender)
        n < 20 -> small[n.toInt()]
        n < 100 -> tens[(n / 10).toInt()] + if (n % 10 != 0L) " " + small[(n % 10).toInt()] else ""
        n < 1_000 -> small[(n / 100).toInt()] + " hundred" + if (n % 100 != 0L) " " + integer(n % 100, gender) else ""
        n < 1_000_000 -> integer(n / 1_000, gender) + " thousand" + if (n % 1_000 != 0L) " " + integer(n % 1_000, gender) else ""
        n < 1_000_000_000 -> integer(n / 1_000_000, gender) + " million" + if (n % 1_000_000 != 0L) " " + integer(n % 1_000_000, gender) else ""
        else -> n.toString()
    }

    override fun number(n: SpokenNumber, gender: Gender): String {
        val i = integer(n.integer, gender)
        if (n.isInteger) return i
        return i + " point " + n.fraction.map { small[it - '0'] }.joinToString(" ")
    }
}

/**
 * Shared Czech/Slovak structure: the decimal part is read as "N celá/celé/celých M"
 * (`celá` agrees with the integer part: 1 celá, 2–4 celé, 0 and 5+ celých; "nula celá" is the
 * established exception), and the fraction is read as a number with each leading zero spoken
 * ("0,05" → "nula celá nula pět").
 */
abstract class WestSlavicNumbers : NumberSpeller {
    protected abstract val zero: String
    protected abstract fun unitWord(d: Int, gender: Gender): String
    protected abstract val teens: Array<String>
    protected abstract val tensWords: Array<String>
    protected abstract fun hundreds(h: Int): String
    protected abstract fun thousands(t: Long): String
    /** Joins tens and units ("dvacet pět" in cs, "dvadsaťpäť" in sk). */
    protected abstract fun joinTensUnits(tens: String, units: String): String
    protected abstract val celaForms: NounForms

    override fun integer(n: Long, gender: Gender): String = when {
        n < 0 -> "mínus " + integer(-n, gender)
        n == 0L -> zero
        n >= 1_000_000 -> n.toString()
        n >= 1_000 -> {
            val rest = n % 1_000
            thousands(n / 1_000) + if (rest != 0L) " " + integer(rest, gender) else ""
        }
        n >= 100 -> {
            val rest = n % 100
            hundreds((n / 100).toInt()) + if (rest != 0L) " " + integer(rest, gender) else ""
        }
        else -> below100(n.toInt(), gender)
    }

    private fun below100(n: Int, gender: Gender): String = when {
        n < 10 -> unitWord(n, gender)
        n < 20 -> teens[n - 10]
        n % 10 == 0 -> tensWords[n / 10]
        // In compounds the last digit takes the form used with a genitive plural noun:
        // cs "dvacet jedna", sk "dvadsaťjeden"; subclasses decide via unitInCompound.
        else -> joinTensUnits(tensWords[n / 10], unitInCompound(n % 10, gender))
    }

    protected open fun unitInCompound(d: Int, gender: Gender): String = unitWord(d, gender)

    override fun number(n: SpokenNumber, gender: Gender): String {
        if (n.isInteger) return integer(n.integer, gender)
        val intPart = if (n.integer == 0L) zero else integer(n.integer, Gender.FEMININE)
        val cela = if (n.integer == 0L) celaForms.one else celaForms.forNumber(SpokenNumber(n.integer))
        val leadingZeros = n.fraction.takeWhile { it == '0' }.length
        val fracValue = n.fraction.toLong()
        val frac = buildList {
            repeat(leadingZeros) { add(zero) }
            if (fracValue != 0L) add(integer(fracValue, Gender.FEMININE))
        }.joinToString(" ")
        return "$intPart $cela $frac"
    }
}

/** Czech numerals. */
object CzechNumbers : WestSlavicNumbers() {
    override val zero = "nula"
    private val units = arrayOf("nula", "jeden", "dva", "tři", "čtyři", "pět", "šest", "sedm", "osm", "devět")
    override fun unitWord(d: Int, gender: Gender): String = when {
        d == 1 && gender == Gender.FEMININE -> "jedna"
        d == 1 && gender == Gender.NEUTER -> "jedno"
        d == 2 && gender != Gender.MASCULINE -> "dvě"
        else -> units[d]
    }
    /** "dvacet jedna mikrosievertů", "dvacet dva procent": the forms used with a genitive plural. */
    override fun unitInCompound(d: Int, gender: Gender): String = when (d) {
        1 -> "jedna"
        2 -> "dva"
        else -> unitWord(d, gender)
    }
    override val teens = arrayOf(
        "deset", "jedenáct", "dvanáct", "třináct", "čtrnáct", "patnáct", "šestnáct", "sedmnáct", "osmnáct", "devatenáct",
    )
    override val tensWords = arrayOf(
        "", "deset", "dvacet", "třicet", "čtyřicet", "padesát", "šedesát", "sedmdesát", "osmdesát", "devadesát",
    )
    override fun hundreds(h: Int): String = when (h) {
        1 -> "sto"
        2 -> "dvě stě"
        3, 4 -> "${units[h]} sta"
        else -> "${units[h]} set"
    }
    override fun thousands(t: Long): String = when {
        t == 1L -> "tisíc"
        t in 2L..4L -> integer(t) + " tisíce"
        else -> integer(t) + " tisíc"
    }
    override fun joinTensUnits(tens: String, units: String) = "$tens $units"
    override val celaForms = NounForms("celá", "celé", "celých", "celých")
}

/** Slovak numerals. */
object SlovakNumbers : WestSlavicNumbers() {
    override val zero = "nula"
    private val units = arrayOf("nula", "jeden", "dva", "tri", "štyri", "päť", "šesť", "sedem", "osem", "deväť")
    override fun unitWord(d: Int, gender: Gender): String = when {
        d == 1 && gender == Gender.FEMININE -> "jedna"
        d == 1 && gender == Gender.NEUTER -> "jedno"
        d == 2 && gender != Gender.MASCULINE -> "dve"
        else -> units[d]
    }
    /** "dvadsaťjeden sekúnd", "dvadsaťdva percent": masculine forms in compounds. */
    override fun unitInCompound(d: Int, gender: Gender): String = units[d]
    override val teens = arrayOf(
        "desať", "jedenásť", "dvanásť", "trinásť", "štrnásť", "pätnásť", "šestnásť", "sedemnásť", "osemnásť", "devätnásť",
    )
    override val tensWords = arrayOf(
        "", "desať", "dvadsať", "tridsať", "štyridsať", "päťdesiat", "šesťdesiat", "sedemdesiat", "osemdesiat", "deväťdesiat",
    )
    override fun hundreds(h: Int): String = when (h) {
        1 -> "sto"
        2 -> "dvesto"
        else -> units[h] + "sto"
    }
    override fun thousands(t: Long): String = when (t) {
        1L -> "tisíc"
        2L -> "dvetisíc"
        else -> integer(t) + "tisíc"
    }
    override fun joinTensUnits(tens: String, units: String) = tens + units
    override val celaForms = NounForms("celá", "celé", "celých", "celých")
}
