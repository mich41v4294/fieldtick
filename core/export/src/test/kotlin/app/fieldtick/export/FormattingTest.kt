package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.StringWriter
import java.time.ZoneId

class FormattingTest {

    @Test
    fun decimal_stripsTrailingZeros_andRoundsHalfUpOnDecimalRepresentation() {
        assertThat(ExportFormat.decimal(3.0, 2)).isEqualTo("3")
        assertThat(ExportFormat.decimal(3.10, 2)).isEqualTo("3.1")
        assertThat(ExportFormat.decimal(2.675, 2)).isEqualTo("2.68") // binary 2.67499.. but decimal 2.675
        assertThat(ExportFormat.decimal(100.0, 2)).isEqualTo("100") // not 1E+2
        assertThat(ExportFormat.decimal(1e-9, 7)).isEqualTo("0")
        assertThat(ExportFormat.decimal(-0.0, 2)).isEqualTo("0")
        assertThat(ExportFormat.decimal(-0.001, 2)).isEqualTo("0")
        assertThat(ExportFormat.decimal(40.558063, 7)).isEqualTo("40.558063")
        assertThat(ExportFormat.decimal(-1.15489163, 7)).isEqualTo("-1.1548916")
        assertThat(ExportFormat.decimal(1.0e7, 2)).isEqualTo("10000000")
    }

    @Test
    fun fixed_keepsZeros() {
        assertThat(ExportFormat.fixed(1.5, 2)).isEqualTo("1.50")
        assertThat(ExportFormat.fixed(-0.0, 3)).isEqualTo("0.000")
        assertThat(ExportFormat.fixed(50.0, 6)).isEqualTo("50.000000")
    }

    @Test
    fun shortest_matchesRadiaCodeCoefficientStyle() {
        assertThat(ExportFormat.shortest(3.706E-4)).isEqualTo("3.706E-4")
        assertThat(ExportFormat.shortest(2774.7268)).isEqualTo("2774.7268")
        assertThat(ExportFormat.shortest(-11.3706)).isEqualTo("-11.3706")
        assertThat(ExportFormat.shortest(1.0)).isEqualTo("1")
        assertThat(ExportFormat.shortest(0.0)).isEqualTo("0")
        assertThat(ExportFormat.shortest(-0.0)).isEqualTo("0")
    }

    @Test
    fun significant() {
        assertThat(ExportFormat.significant(0.12345)).isEqualTo("0.123")
        assertThat(ExportFormat.significant(2.3456)).isEqualTo("2.35")
        assertThat(ExportFormat.significant(23.456)).isEqualTo("23.5")
        assertThat(ExportFormat.significant(234.56)).isEqualTo("235")
        assertThat(ExportFormat.significant(23456.0)).isEqualTo("23456")
        assertThat(ExportFormat.significant(0.0004)).isEqualTo("0")
        assertThat(ExportFormat.significant(0.0)).isEqualTo("0")
        assertThat(ExportFormat.significant(0.05)).isEqualTo("0.05")
    }

    @Test
    fun nonFinite_throws() {
        assertThrows(IllegalArgumentException::class.java) { ExportFormat.decimal(Double.NaN, 2) }
        assertThrows(IllegalArgumentException::class.java) { ExportFormat.shortest(Double.POSITIVE_INFINITY) }
    }

    @Test
    fun czechLocale_stillUsesDotsAndAsciiDigits() = TestSupport.withCzechDefaults {
        assertThat(String.format("%.2f", 1.5)).isEqualTo("1,50") // proves the trap is armed
        assertThat(ExportFormat.decimal(1.5, 2)).isEqualTo("1.5")
        assertThat(ExportFormat.fixed(1.5, 2)).isEqualTo("1.50")
        assertThat(ExportFormat.significant(0.123)).isEqualTo("0.123")
        assertThat(ExportFormat.isoUtcMillis(0)).isEqualTo("1970-01-01T00:00:00.000Z")
    }

    @Test
    fun timeFormats() {
        val ms = 1_766_480_215_347L // 2025-12-23T08:56:55.347Z
        assertThat(ExportFormat.isoUtcMillis(ms)).isEqualTo("2025-12-23T08:56:55.347Z")
        assertThat(ExportFormat.isoUtcSeconds(ms)).isEqualTo("2025-12-23T08:56:55Z")
        assertThat(ExportFormat.pattern(ms, "yyyy-MM-dd HH-mm-ss", ZoneId.of("Europe/Prague"))).isEqualTo("2025-12-23 09-56-55")
        assertThat(ExportFormat.isoUtcMillis(-1)).isEqualTo("1969-12-31T23:59:59.999Z")
    }

    @Test
    fun singleLineCell() {
        assertThat("a\tb\nc\rd\u0001e".singleLineCell()).isEqualTo("a b c d e")
        assertThat("clean".singleLineCell()).isEqualTo("clean")
    }
}

class XmlWriterTest {

    private fun write(block: XmlWriter.() -> Unit): String = StringWriter().also { XmlWriter(it).apply(block) }.toString()

    @Test
    fun escapesTextAndAttributes_andRoundTripsThroughParser() {
        val nasty = "a<b>&c\"d'e ]]> f\tg\nh\ri"
        val xml = write {
            declaration()
            start("root", "attr" to nasty)
            leaf("t", nasty)
            leafCdata("c", nasty)
            endAll()
        }
        assertThat(xml).contains("&lt;b&gt;&amp;c")
        assertThat(xml).contains("attr=\"a&lt;b&gt;&amp;c&quot;d&apos;e ]]&gt; f&#9;g&#10;h&#13;i\"")
        assertThat(xml).contains("<![CDATA[a<b>&c\"d'e ]]]]><![CDATA[> f\tg\nh\ri]]>")
        val doc = TestSupport.parseXml(xml)
        val root = doc.documentElement
        assertThat(root.getAttribute("attr")).isEqualTo(nasty)
        assertThat(root.el("t").textContent).isEqualTo(nasty)
        // CR inside CDATA is normalised to LF by XML parsers; everything else survives.
        assertThat(root.el("c").textContent).isEqualTo(nasty.replace('\r', '\n'))
    }

    @Test
    fun dropsInvalidXmlCharacters_everywhereIncludingCdata() {
        val bad = "ok\u0000\u0001\u0008\u000B\u000C\u001F\uFFFE\uFFFF\uD800x\uDC00y\uD83D\uDE00z"
        val clean = XmlWriter.stripInvalidXmlChars(bad)
        assertThat(clean).isEqualTo("okxy\uD83D\uDE00z") // lone surrogates dropped, valid pair kept
        val xml = write {
            start("r", "a" to bad)
            leaf("t", bad)
            leafCdata("c", bad)
            comment("x -- y-")
            end()
        }
        val doc = TestSupport.parseXml(xml) // would throw on any invalid char
        assertThat(doc.documentElement.el("t").textContent).isEqualTo("okxy\uD83D\uDE00z")
        assertThat(doc.documentElement.el("c").textContent).isEqualTo("okxy\uD83D\uDE00z")
    }

    @Test
    fun cdata_withMultipleTerminators() {
        val s = "]]>]]>]]]>"
        val doc = TestSupport.parseXml(write { leafCdata("c", s) })
        assertThat(doc.documentElement.textContent).isEqualTo(s)
    }

    @Test
    fun prettyPrinting_andSelfClosing() {
        val xml = write {
            start("a")
            leaf("b", "1")
            empty("c", "k" to "v", "skip" to null)
            end()
        }
        assertThat(xml).isEqualTo("<a>\n  <b>1</b>\n  <c k=\"v\" />\n</a>\n")
    }
}
