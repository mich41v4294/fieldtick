package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Golden output of both former writer classes (export streaming style, integration block style) on the merged class. */
class JsonWriterTest {
    @Test fun streamingPrettyWithTrailingNewline() {
        val sb = StringBuilder()
        JsonWriter(sb, pretty = true, endWithNewline = true).apply {
            beginObject()
            name("a").value(1L)
            name("s").value("x\"y\u2028")
            name("empty").beginArray().endArray()
            name("pos").beginArray(compact = true).value(1.5, 3).value(Double.NaN, 3).nullValue().endArray()
            name("nested").beginObject().name("t").value(true).endObject()
            endObject()
        }
        assertThat(sb.toString()).isEqualTo(
            "{\n  \"a\": 1,\n  \"s\": \"x\\\"y\\u2028\",\n  \"empty\": [],\n  \"pos\": [1.5, null, null],\n" +
                "  \"nested\": {\n    \"t\": true\n  }\n}\n",
        )
    }

    @Test fun streamingCompact() {
        val sb = StringBuilder()
        JsonWriter(sb, pretty = false, endWithNewline = true).apply {
            beginObject(); name("k").beginArray().value(1L).value("v").endArray(); endObject()
        }
        assertThat(sb.toString()).isEqualTo("{\"k\":[1,\"v\"]}\n")
    }

    @Test fun builderCompact() {
        val w = JsonWriter.buffered()
        w.obj {
            field("name", "a\nb"); field("n", 3); field("l", 4_000_000_000L); field("ok", false)
            number("x", 1.2300004, 3); number("bad", Double.NaN); nullableNumber("nn", null); optionalNumber("gone", null)
            optionalNumber("here", 2.0, 2)
            objField("o") { field("z", "1") }
            arrField("a") { item("p"); itemRaw("{\"r\":1}") }
        }
        assertThat(w.toString()).isEqualTo(
            "{\"name\":\"a\\nb\",\"n\":3,\"l\":4000000000,\"ok\":false,\"x\":1.23,\"bad\":0,\"nn\":null,\"here\":2," +
                "\"o\":{\"z\":\"1\"},\"a\":[\"p\",{\"r\":1}]}",
        )
    }

    @Test fun builderPretty() {
        val w = JsonWriter.buffered(pretty = true)
        w.obj { field("a", 1); arrField("l") { item("x") }; objField("e") {} }
        assertThat(w.toString()).isEqualTo("{\n  \"a\": 1,\n  \"l\": [\n    \"x\"\n  ],\n  \"e\": {}\n}")
    }

    @Test fun decimalNeverPrintsNegativeZeroOrExponent() {
        assertThat(NumberText.decimal(-0.0000004, 6)).isEqualTo("0")
        assertThat(NumberText.decimal(1234.56789, 3)).isEqualTo("1234.568")
        assertThat(NumberText.decimal(1e-9, 12)).isEqualTo("0.000000001")
    }
}
