package app.fieldtick.model.crash

/**
 * Removes personal data from text that goes into a local crash record: coordinates, contact data, Bluetooth and
 * network addresses and detector serial numbers. Exception messages and log lines are free text, so they are
 * scrubbed before they touch the disk; the bug-report ZIP redacts them a second time (salted hashes).
 */
object CrashScrubber {
    private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val SERIAL = Regex("""\b(?:RC|SC|BG|AF|RS|OGD|GM|KC|ATOM|SN)-[A-Za-z0-9][A-Za-z0-9_-]*\b""", RegexOption.IGNORE_CASE)
    private val IDENTIFIER_FIELD = Regex(
        """\b(deviceSerial|serialNumber|storageKey|deviceKey|watchId|nodeId|host|address|serial|mac|usbSerial|bleAddress)\b(\s*[=:]\s*)("[^"]*"|'[^']*'|[^\s,;)\]}]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val GEO_FIELD = Regex("""\b(lat|lon|lng|latitude|longitude|alt|altitude|altitudeM)\b(\s*[=:]\s*)-?\d+(?:\.\d+)?(?:E-?\d+)?""", RegexOption.IGNORE_CASE)
    private val COORD_PAIR = Regex("""-?\d{1,3}\.\d{3,}\s*[,;]\s*-?\d{1,3}\.\d{3,}""")
    private val TEXT_FIELD = Regex(
        """\b(note|name|observer|observerName|sessionName|title|email|phone|mobile|telephone|user|username|fullName|firstName|lastName)\b(\s*[=:]\s*)("[^"]*"|'[^']*'|[^\s,;)\]}]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val EMAIL = Regex("""\b[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}\b""")
    private val INTERNATIONAL_PHONE = Regex("""\+[0-9][0-9\s().-]{5,}[0-9]""")
    /** File URIs and paths can hold user names and file names the user chose. */
    private val CONTENT_URI = Regex("""\b(?:content|file)://\S+""")
    private val USER_PATH = Regex("""/(?:storage/emulated/\d+|sdcard|data/user/\d+/[\w.]+|Users/[^/\s]+|home/[^/\s]+)/\S*""")

    fun text(s: String): String {
        var t = s
        t = EMAIL.replace(t, "<email>")
        t = MAC.replace(t, "<mac>")
        t = SERIAL.replace(t, "<serial>")
        t = IDENTIFIER_FIELD.replace(t) { it.groupValues[1] + it.groupValues[2] + "<id>" }
        t = GEO_FIELD.replace(t) { it.groupValues[1] + it.groupValues[2] + "<redacted>" }
        t = COORD_PAIR.replace(t, "<coordinates>")
        t = TEXT_FIELD.replace(t) { it.groupValues[1] + it.groupValues[2] + "<redacted>" }
        t = CONTENT_URI.replace(t, "<uri>")
        t = USER_PATH.replace(t, "<path>")
        t = INTERNATIONAL_PHONE.replace(t, "<phone>")
        t = IPV4.replace(t) { if (it.value.split('.').all { p -> p.toInt() <= 255 }) "<ip>" else it.value }
        return t
    }

    /** One exception message: scrubbed and shortened (messages sometimes embed whole payloads). */
    fun message(s: String?, maxChars: Int = 300): String {
        val t = text(s.orEmpty().replace('\n', ' ').replace('\r', ' ')).trim()
        return if (t.length > maxChars) t.take(maxChars) + "..." else t
    }
}
