package app.fieldtick.capture

import app.fieldtick.codec.hexToBytesOrNull
import app.fieldtick.codec.toHex
import java.security.MessageDigest
import java.util.Locale

/** Turns an identifier into a short stable code such as `#1a2b3c4d` (salted, not reversible). */
fun interface IdHasher {
    fun hash(value: String): String
}

/** Default hasher: `#` + first 4 bytes of SHA-256(salt, NUL, upper-cased value). */
class SaltedHasher(private val salt: String) : IdHasher {
    override fun hash(value: String): String {
        val v = value.trim().uppercase(Locale.ROOT)
        if (v.isEmpty()) return ""
        val d = MessageDigest.getInstance("SHA-256").digest((salt + "\u0000" + v).toByteArray(Charsets.UTF_8))
        return "#" + d.copyOf(4).toHex()
    }
}

/** What the user asked to keep. Everything else is redacted. */
data class RedactionOptions(
    /** The advertised / GAP / USB product name stays (it identifies the model); off replaces it with a code. */
    val keepDeviceName: Boolean = true,
    /** Identifiers the app already knows are sensitive (detector serial from a driver, saved addresses, user-typed names). */
    val extraSensitive: Set<String> = emptySet(),
)

/** What was removed, by kind, for the review screen and manifest. */
data class RedactionReport(val counts: Map<String, Int>, val byGroup: Map<ShareGroup, Map<String, Int>> = emptyMap()) {
    val total: Int get() = counts.values.sum()
    fun count(kind: String): Int = counts[kind] ?: 0

    companion object { val EMPTY = RedactionReport(emptyMap()) }
}

/** Redacted copy plus what changed. */
data class RedactionResult(val data: CaptureData, val report: RedactionReport)

/**
 * Hex-aware redaction of a capture. Identifiers can hide in raw payloads, so besides the text rules (Bluetooth
 * addresses in any format, IPv4/IPv6, e-mail, coordinates, serial numbers, possessive owner names) the byte
 * scanner looks for: the device's own address as 6 bytes in either order, the serial numbers as ASCII, UTF-16LE and
 * (for numeric serials) 32-bit big/little endian, and text addresses/IPs inside ASCII payloads. Matched bytes are
 * zeroed in place so the frame keeps its length; the ranges are listed in `redacted`. Phone locations, photos
 * and the owner's name are never collected in the first place.
 */
class CaptureRedactor(private val hasher: IdHasher, private val options: RedactionOptions = RedactionOptions()) {

    private class Tally {
        val counts = linkedMapOf<String, Int>()
        val byGroup = linkedMapOf<ShareGroup, MutableMap<String, Int>>()
        private var current: ShareGroup? = null
        fun add(kind: String, n: Int = 1) {
            if (n <= 0) return
            counts[kind] = (counts[kind] ?: 0) + n
            current?.let { g -> byGroup.getOrPut(g) { linkedMapOf() }.merge(kind, n, Int::plus) }
        }
        fun <T> section(group: ShareGroup, block: () -> T): T { current = group; try { return block() } finally { current = null } }
    }

    /** Raw strings considered identifying, discovered from [data] plus [RedactionOptions.extraSensitive]. */
    private class Sensitive(
        val ids: List<String>,
        val addressBytes: List<ByteArray>,
        val byteNeedles: List<Pair<ByteArray, String>>,
    )

    fun redact(data: CaptureData): RedactionResult {
        val tally = Tally()
        val s = collect(data)
        val out = data.copy(
            advertisements = tally.section(ShareGroup.ADVERTISEMENT) { data.advertisements.map { redactAdvertisement(it, s, tally) } },
            gatt = tally.section(ShareGroup.SERVICES) { data.gatt?.let { redactGatt(it, s, tally) } },
            usb = tally.section(ShareGroup.SERVICES) { data.usb?.let { redactUsb(it, s, tally) } },
            lan = tally.section(ShareGroup.SERVICES) { data.lan?.let { redactLan(it, s, tally) } },
            deviceInfo = tally.section(ShareGroup.DEVICE_INFO) { data.deviceInfo.map { redactInfo(it, s, tally) } },
            frames = tally.section(ShareGroup.RAW_FRAMES) {
                data.frames.map { f ->
                    val (hex, spans) = redactHex(f.hex, s, tally)
                    f.copy(hex = hex, redactions = (f.redactions + spans).sortedBy { it.offset })
                }
            },
            markers = tally.section(ShareGroup.MARKERS) { data.markers.map { it.copy(note = text(it.note, s, tally)) } },
            notes = tally.section(ShareGroup.NOTES) { text(data.notes, s, tally) },
            extras = data.extras.map { x -> tally.section(x.group) { x.copy(text = text(x.text, s, tally)) } },
            errors = data.errors.map { text(it, s, tally) },
            userModelHint = data.userModelHint?.let { text(it, s, tally) },
        )
        return RedactionResult(out, RedactionReport(tally.counts, tally.byGroup.mapValues { it.value.toMap() }))
    }

    // ---- discovery of what is sensitive ---------------------------------------------------------

    private fun collect(data: CaptureData): Sensitive {
        val ids = LinkedHashSet<String>()
        val addresses = LinkedHashSet<ByteArray>()
        val addrSeen = HashSet<String>()
        fun addAddress(raw: String?) {
            val bytes = parseAddress(raw) ?: return
            if (addrSeen.add(bytes.toHex())) addresses += bytes
            raw?.trim()?.takeIf { it.length >= 6 }?.let { ids += it }
        }
        fun addId(raw: String?) {
            val v = raw?.trim().orEmpty()
            if (v.length >= 4) ids += v
        }
        data.advertisements.forEach { addAddress(it.address) }
        data.usb?.let { addId(it.serial) }
        data.lan?.let { addId(it.host); if (parseAddress(it.host) != null) addAddress(it.host) }
        data.deviceInfo.filter { isSerialLabel(it.label) || it.source.endsWith("2a25") }.forEach { addId(it.text) }
        data.gatt?.services?.flatMap { it.characteristics }?.filter { CandidateMapper.shortUuid(it.uuid).equals("2a25", true) }?.forEach { c ->
            c.valueHex?.hexToBytesOrNull()?.toString(Charsets.US_ASCII)?.trim('\u0000', ' ')?.let(::addId)
        }
        options.extraSensitive.forEach { v -> addAddress(v); addId(v) }
        if (!options.keepDeviceName) {
            data.advertisements.forEach { addId(it.name) }
            data.usb?.let { addId(it.product); addId(it.manufacturer) }
            data.lan?.let { addId(it.serviceName) }
        }
        val sortedIds = ids.sortedByDescending { it.length }
        val needles = ArrayList<Pair<ByteArray, String>>()
        val needleSeen = HashSet<String>()
        fun needle(bytes: ByteArray, kind: String) {
            if (bytes.size >= 4 && needleSeen.add(bytes.toHex() + kind)) needles += bytes to kind
        }
        for (id in sortedIds) {
            val up = id
            needle(up.toByteArray(Charsets.US_ASCII), "serial")
            needle(up.toByteArray(Charsets.UTF_16LE), "serial")
            if (up.length >= 6 && up.all { it.isDigit() } && up.length <= 10) up.toLongOrNull()?.takeIf { it in 0..0xFFFFFFFFL }?.let { n ->
                val be = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
                needle(be, "serial"); needle(be.reversedArray(), "serial")
            }
        }
        for (a in addresses) {
            needle(a, "address"); needle(a.reversedArray(), "address")
        }
        return Sensitive(sortedIds, addresses.toList(), needles)
    }

    // ---- per-structure ---------------------------------------------------------------------------

    private fun redactAdvertisement(a: CaptureAdvertisement, s: Sensitive, t: Tally) = a.copy(
        name = a.name?.let { name(it, s, t) },
        address = a.address?.let { t.add("address"); "MAC" + hasher.hash(it.replace('-', ':')) },
        manufacturerData = a.manufacturerData.mapValues { redactHex(it.value, s, t).first },
        serviceData = a.serviceData.mapValues { redactHex(it.value, s, t).first },
        rawHex = a.rawHex?.let { redactHex(it, s, t).first },
    )

    private fun redactGatt(g: GattCapture, s: Sensitive, t: Tally) = g.copy(
        services = g.services.map { svc ->
            svc.copy(characteristics = svc.characteristics.map { c ->
                val isSerial = CandidateMapper.shortUuid(c.uuid).equals("2a25", true)
                val value = when {
                    c.valueHex == null -> null
                    isSerial -> {
                        t.add("serial")
                        val raw = c.valueHex.hexToBytesOrNull()?.toString(Charsets.US_ASCII)?.trim('\u0000', ' ').orEmpty()
                        hasher.hash(raw).toByteArray(Charsets.US_ASCII).toHex()
                    }
                    else -> redactHex(c.valueHex, s, t).first
                }
                c.copy(
                    valueHex = value,
                    readError = c.readError?.let { text(it, s, t) },
                    descriptors = c.descriptors.map { d -> d.copy(valueHex = d.valueHex?.let { redactHex(it, s, t).first }) },
                )
            })
        },
    )

    private fun redactUsb(u: UsbCapture, s: Sensitive, t: Tally) = u.copy(
        manufacturer = u.manufacturer?.let { name(it, s, t) },
        product = u.product?.let { name(it, s, t) },
        serial = u.serial?.let { t.add("serial"); "serial" + hasher.hash(it) },
        rawDescriptorsHex = u.rawDescriptorsHex?.let { redactHex(it, s, t).first },
    )

    private fun redactLan(l: LanCapture, s: Sensitive, t: Tally) = l.copy(
        host = l.host.let { t.add("host"); "HOST" + hasher.hash(it) },
        serviceName = l.serviceName?.let { name(it, s, t) },
        txt = l.txt.mapValues { text(it.value, s, t) },
        probes = l.probes.map { p ->
            p.copy(
                target = text(p.target.replace(l.host, "HOST" + hasher.hash(l.host)), s, t),
                headers = p.headers.mapValues { text(it.value, s, t) },
                bodySample = p.bodySample?.let { text(it.replace(l.host, "HOST" + hasher.hash(l.host)), s, t) },
                error = p.error?.let { text(it.replace(l.host, "HOST" + hasher.hash(l.host)), s, t) },
            )
        },
    )

    private fun redactInfo(e: DeviceInfoEntry, s: Sensitive, t: Tally): DeviceInfoEntry {
        if (isSerialLabel(e.label) || e.source.endsWith("2a25")) {
            t.add("serial")
            val raw = e.text ?: e.hex?.hexToBytesOrNull()?.toString(Charsets.US_ASCII).orEmpty()
            val code = hasher.hash(raw)
            return e.copy(text = code, hex = code.toByteArray(Charsets.US_ASCII).toHex())
        }
        return e.copy(text = e.text?.let { name(it, s, t) }, hex = e.hex?.let { redactHex(it, s, t).first })
    }

    private fun isSerialLabel(label: String) = label.contains("serial", ignoreCase = true) || label.equals("SN", true)

    // ---- text ------------------------------------------------------------------------------------

    /** A device name: kept (after identifier removal) or replaced by a code when the user opted out. */
    private fun name(value: String, s: Sensitive, t: Tally): String {
        if (!options.keepDeviceName) { t.add("name"); return "name" + hasher.hash(value) }
        return text(possessive(value, t), s, t)
    }

    private fun possessive(value: String, t: Tally): String {
        val m = POSSESSIVE.find(value) ?: return value
        t.add("name")
        return "<name>" + value.substring(m.range.last + 1 - 2) // keep "'s"
    }

    /** Free text with no capture context: addresses, IPs, e-mail, coordinates and serial patterns replaced. */
    fun redactText(value: String): String = text(value, Sensitive(emptyList(), emptyList(), emptyList()), Tally())

    private fun text(value: String, s: Sensitive, t: Tally): String {
        if (value.isEmpty()) return value
        var r = value
        for (id in s.ids) {
            if (r.contains(id, ignoreCase = true)) {
                val kind = if (parseAddress(id) != null) "address" else "serial"
                var n = 0
                r = r.replace(Regex(Regex.escape(id), RegexOption.IGNORE_CASE)) { n++; (if (kind == "address") "MAC" else "serial") + hasher.hash(id) }
                t.add(kind, n)
            }
        }
        r = MAC.replace(r) { t.add("address"); "MAC" + hasher.hash(it.value.replace('-', ':')) }
        r = MAC_DOTTED.replace(r) { t.add("address"); "MAC" + hasher.hash(it.value) }
        r = MAC_COMPACT.replace(r) { m -> if (looksLikeHexAddress(m.value)) { t.add("address"); "MAC" + hasher.hash(m.value) } else m.value }
        r = IPV4.replace(r) { m -> if (validIpv4(m.value)) { t.add("ip"); "IP" + hasher.hash(m.value) } else m.value }
        r = IPV6.replace(r) { m -> if (m.value.count { it == ':' } >= 3 && !m.value.contains("MAC")) { t.add("ip"); "IP" + hasher.hash(m.value) } else m.value }
        r = RC_SERIAL.replace(r) { t.add("serial"); "serial" + hasher.hash(it.value) }
        r = SN_FIELD.replace(r) { m -> t.add("serial"); m.groupValues[1] + m.groupValues[2] + "serial" + hasher.hash(m.groupValues[3]) }
        r = EMAIL.replace(r) { t.add("email"); "<redacted>" }
        r = COORD_PAIR.replace(r) { t.add("coordinates"); "<coordinates>" }
        r = GEO_FIELD.replace(r) { m -> t.add("coordinates"); m.groupValues[1] + "=<redacted>" }
        return r
    }

    // ---- hex -------------------------------------------------------------------------------------

    /** Returns the masked hex and the masked byte ranges (relative to this payload). */
    private fun redactHex(hex: String, s: Sensitive, t: Tally): Pair<String, List<RedactedSpan>> {
        val bytes = hex.hexToBytesOrNull() ?: return hex to emptyList()
        val spans = ArrayList<RedactedSpan>()
        // 1. byte patterns
        for ((needle, kind) in s.byteNeedles) {
            var i = indexOf(bytes, needle, 0)
            while (i >= 0) {
                spans += RedactedSpan(i, needle.size, kind)
                i = indexOf(bytes, needle, i + needle.size)
            }
        }
        // 2. text inside ASCII payloads (addresses, IPs, e-mail, known ids already covered above)
        val ascii = String(CharArray(bytes.size) { val b = bytes[it].toInt() and 0xFF; if (b in 0x20..0x7E) b.toChar() else '\u0001' })
        for ((re, kind) in listOf(MAC to "address", MAC_DOTTED to "address", IPV4 to "ip", EMAIL to "email", RC_SERIAL to "serial")) {
            re.findAll(ascii).forEach { m ->
                if (kind == "ip" && !validIpv4(m.value)) return@forEach
                spans += RedactedSpan(m.range.first, m.value.length, kind)
            }
        }
        if (spans.isEmpty()) return hex to emptyList()
        val merged = mergeSpans(spans)
        val out = bytes.copyOf()
        for (sp in merged) {
            for (i in sp.offset until sp.offset + sp.length) out[i] = 0
            t.add(sp.kind)
        }
        return out.toHex() to merged
    }

    // ---- util ------------------------------------------------------------------------------------

    private fun mergeSpans(spans: List<RedactedSpan>): List<RedactedSpan> {
        val sorted = spans.sortedWith(compareBy({ it.offset }, { -it.length }))
        val out = ArrayList<RedactedSpan>()
        for (sp in sorted) {
            val last = out.lastOrNull()
            if (last != null && sp.offset <= last.offset + last.length) {
                val end = maxOf(last.offset + last.length, sp.offset + sp.length)
                out[out.lastIndex] = RedactedSpan(last.offset, end - last.offset, last.kind)
            } else out += sp
        }
        return out
    }

    private fun indexOf(h: ByteArray, n: ByteArray, from: Int): Int {
        if (n.isEmpty() || h.size < n.size) return -1
        var i = from
        outer@ while (i <= h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) { i++; continue@outer }
            return i
        }
        return -1
    }

    companion object {
        private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
        private val MAC_DOTTED = Regex("""\b[0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4}\b""")
        private val MAC_COMPACT = Regex("""\b[0-9A-Fa-f]{12}\b""")
        private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
        private val IPV6 = Regex("""\b(?:[0-9A-Fa-f]{1,4}:){3,7}[0-9A-Fa-f]{1,4}\b""")
        private val RC_SERIAL = Regex("""\bRC-\d{3}[A-Za-z]?-\d{3,}\b""", RegexOption.IGNORE_CASE)
        private val SN_FIELD = Regex("""\b(S/N|SN|serial(?: ?(?:number|no\.?))?)(\s*[:=#-]?\s*)([A-Za-z0-9][A-Za-z0-9_-]{3,})""", RegexOption.IGNORE_CASE)
        private val EMAIL = Regex("""\b[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}\b""")
        private val COORD_PAIR = Regex("""-?\d{1,3}\.\d{3,}\s*[,;]\s*-?\d{1,3}\.\d{3,}""")
        private val GEO_FIELD = Regex("""\b(lat|lon|lng|latitude|longitude|alt|altitude)\s*[=:]\s*-?\d+(?:\.\d+)?""", RegexOption.IGNORE_CASE)
        /** "Anna's Geiger": the owner's first name leaks through the advertised name. */
        private val POSSESSIVE = Regex("""^\p{L}{2,20}['\u2019]s(?=\s)""")

        private fun validIpv4(s: String) = s.split('.').all { (it.toIntOrNull() ?: 999) in 0..255 } && s != "0.0.0.0"

        /** Twelve hex digits only count as an address when they contain a hex letter (a 12-digit decimal is just a number). */
        private fun looksLikeHexAddress(s: String) = s.any { it in 'a'..'f' || it in 'A'..'F' }

        /** Parses `AA:BB:CC:DD:EE:FF`, `AA-BB-...`, `aabb.ccdd.eeff`, `AABBCCDDEEFF`; null when it is not a 6-byte address. */
        fun parseAddress(raw: String?): ByteArray? {
            val v = raw?.trim() ?: return null
            if (!(MAC.matches(v) || MAC_DOTTED.matches(v) || (MAC_COMPACT.matches(v)))) return null
            return v.replace(".", "").hexToBytesOrNull()?.takeIf { it.size == 6 }
        }
    }
}
