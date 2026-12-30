package app.fieldtick.json

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class JsonLenientTest {
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private val o = obj(
        """{"s":"  hi ","n":12,"f":"3,5","neg":-2,"d":12.0,"frac":12.7,"nul":null,"nulltext":"null","blank":" ","t":true,"one":1,
            |"yes":" YES ","off":"off","bad":"x","obj":{"a":1}}""".trimMargin(),
    )

    @Test fun strReturnsPrimitivesAsWrittenAndNothingElse() {
        assertThat(o.str("s")).isEqualTo("  hi ")
        assertThat(o.str("n")).isEqualTo("12")
        assertThat(o.str("nul")).isNull()
        assertThat(o.str("obj")).isNull()
        assertThat(o.str("missing")).isNull()
    }

    @Test fun textRendersAnyPrimitive() {
        assertThat(o.text("s")).isEqualTo("  hi ")
        assertThat(o.text("n")).isEqualTo("12")
        assertThat(o.text("t")).isEqualTo("true")
        assertThat(o.text("obj")).isNull()
    }

    @Test fun stringTakesTheFirstNonBlankKey() {
        assertThat(o.string("blank", "nulltext", "nul", "s")).isEqualTo("hi")
        assertThat(o.string("blank", "nulltext")).isNull()
    }

    @Test fun numbers() {
        assertThat(o.int("n")).isEqualTo(12)
        assertThat(o.longOrNull("n")).isEqualTo(12L)
        assertThat(o.longOrNull("frac")).isNull()
        assertThat(o.long("missing")).isEqualTo(0L)
        assertThat(o.long("missing", 7L)).isEqualTo(7L)
        assertThat(o.double("missing", "f")).isEqualTo(3.5)
        assertThat(o.double("bad")).isNull()
        assertThat(o.wholeNumber("neg", "frac", "d")).isEqualTo(12L)
        assertThat(o.wholeNumber("neg", "frac")).isNull()
        assertThat(o.truncatedLong("frac")).isEqualTo(12L)
        assertThat(o.truncatedLong("bad")).isNull()
        assertThat(o.truncatedLong("nul")).isNull()
    }

    @Test fun booleans() {
        assertThat(o.boolOrNull("t")).isTrue()
        assertThat(o.boolOrNull("one")).isNull()
        assertThat(o.bool("missing")).isFalse()
        assertThat(o.flag("one")).isTrue()
        assertThat(o.flag("yes")).isTrue()
        assertThat(o.flag("off")).isFalse()
        assertThat(o.flagOrNull("missing")).isNull()
        assertThat(o.flagOrNull("nul")).isNull()
    }
}
