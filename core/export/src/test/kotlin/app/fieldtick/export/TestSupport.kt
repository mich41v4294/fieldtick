package app.fieldtick.export

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import java.util.TimeZone
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory

internal object TestSupport {
    fun fixture(name: String): String =
        TestSupport::class.java.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    fun fixtureBytes(name: String): ByteArray =
        TestSupport::class.java.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }

    fun parseXml(xml: String): Document =
        secureDocumentBuilderFactory().newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))

    /** Runs [block] with a Czech default locale and a non-UTC default zone, restoring both. */
    fun <T> withCzechDefaults(block: () -> T): T {
        val l = Locale.getDefault()
        val tz = TimeZone.getDefault()
        Locale.setDefault(Locale.forLanguageTag("cs-CZ"))
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
        return try {
            block()
        } finally {
            Locale.setDefault(l)
            TimeZone.setDefault(tz)
        }
    }

    /** Validates [xml] against the XSD at [xsdPath] with the JDK validator; throws on error. */
    fun validate(xml: String, xsdPath: String) {
        val sf = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        val schema = sf.newSchema(File(xsdPath))
        schema.newValidator().validate(StreamSource(xml.reader()))
    }

    fun sysProp(key: String): String? = System.getProperty(key)?.takeIf { it.isNotBlank() }

    /** Writes [content] to `$fieldtick.sampleOut/name` if that property is set. */
    fun writeSample(name: String, content: String) {
        val dir = sysProp("fieldtick.sampleOut") ?: return
        File(dir).mkdirs()
        File(dir, name).writeText(content, Charsets.UTF_8)
    }
}

internal fun Element.el(name: String): Element = child(name) ?: error("No <$name> under <${localNameOrName()}>")
internal fun Element.els(name: String): List<Element> = children(name)
