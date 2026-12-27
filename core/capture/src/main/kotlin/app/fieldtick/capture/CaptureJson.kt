package app.fieldtick.capture

import app.fieldtick.detector.FrameDirection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** JSON shapes of the capture format v2 (see docs/drivers/CAPTURE_FORMAT.md). Encoding is stable: keys never move. */
internal object CaptureJson {
    val json = Json { prettyPrint = true; prettyPrintIndent = "  " }

    // ---- advertisement.json -------------------------------------------------------------------

    fun advertisement(items: List<CaptureAdvertisement>, truncated: Boolean): JsonObject = buildJsonObject {
        put("snapshots", buildJsonArray {
            items.forEach { a ->
                add(buildJsonObject {
                    put("t", a.tMs)
                    a.name?.let { put("name", it) }
                    a.address?.let { put("address", it) }
                    a.rssi?.let { put("rssi", it) }
                    a.connectable?.let { put("connectable", it) }
                    put("serviceUuids", JsonArray(a.serviceUuids.map(::JsonPrimitive)))
                    put("manufacturerData", buildJsonObject { a.manufacturerData.toSortedMap().forEach { (k, v) -> put("%04X".format(k), v) } })
                    put("serviceData", buildJsonObject { a.serviceData.toSortedMap().forEach { (k, v) -> put(k, v) } })
                    a.rawHex?.let { put("rawHex", it) }
                })
            }
        })
        if (truncated) put("truncated", true)
    }

    fun parseAdvertisements(o: JsonObject): List<CaptureAdvertisement> =
        (o["snapshots"] as? JsonArray).orEmpty().map { e ->
            val a = e.jsonObject
            CaptureAdvertisement(
                tMs = a.long("t"), name = a.str("name"), address = a.str("address"), rssi = a.int("rssi"),
                connectable = (a["connectable"] as? JsonPrimitive)?.booleanOrNull,
                serviceUuids = (a["serviceUuids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
                manufacturerData = (a["manufacturerData"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                    k.toIntOrNull(16)?.let { it to v.jsonPrimitive.content }
                }.toMap(),
                serviceData = (a["serviceData"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content },
                rawHex = a.str("rawHex"),
            )
        }

    // ---- gatt.json ----------------------------------------------------------------------------

    fun gatt(g: GattCapture): JsonObject = buildJsonObject {
        g.mtu?.let { put("mtu", it) }
        put("services", buildJsonArray {
            g.services.forEach { s ->
                add(buildJsonObject {
                    put("uuid", s.uuid)
                    put("primary", s.primary)
                    put("characteristics", buildJsonArray {
                        s.characteristics.forEach { c ->
                            add(buildJsonObject {
                                put("uuid", c.uuid)
                                put("properties", JsonArray(c.properties.sorted().map(::JsonPrimitive)))
                                put("propertiesRaw", c.propertiesRaw)
                                c.valueHex?.let { put("valueHex", it) }
                                c.readError?.let { put("readError", it) }
                                put("descriptors", buildJsonArray {
                                    c.descriptors.forEach { d ->
                                        add(buildJsonObject {
                                            put("uuid", d.uuid)
                                            d.valueHex?.let { put("valueHex", it) }
                                        })
                                    }
                                })
                            })
                        }
                    })
                })
            }
        })
    }

    fun parseGatt(o: JsonObject): GattCapture = GattCapture(
        mtu = o.int("mtu"),
        services = (o["services"] as? JsonArray).orEmpty().map { se ->
            val s = se.jsonObject
            GattServiceInfo(
                uuid = s.str("uuid").orEmpty(),
                primary = (s["primary"] as? JsonPrimitive)?.booleanOrNull ?: true,
                characteristics = (s["characteristics"] as? JsonArray).orEmpty().map { ce ->
                    val c = ce.jsonObject
                    GattCharacteristicInfo(
                        uuid = c.str("uuid").orEmpty(),
                        properties = (c["properties"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet(),
                        propertiesRaw = c.int("propertiesRaw") ?: 0,
                        valueHex = c.str("valueHex"),
                        readError = c.str("readError"),
                        descriptors = (c["descriptors"] as? JsonArray).orEmpty().map { de ->
                            val d = de.jsonObject
                            GattDescriptorInfo(d.str("uuid").orEmpty(), d.str("valueHex"))
                        },
                    )
                },
            )
        },
    )

    // ---- usb.json -----------------------------------------------------------------------------

    fun usb(u: UsbCapture): JsonObject = buildJsonObject {
        put("vendorId", "%04X".format(u.vendorId))
        put("productId", "%04X".format(u.productId))
        put("deviceClass", u.deviceClass)
        put("deviceSubclass", u.deviceSubclass)
        put("deviceProtocol", u.deviceProtocol)
        u.usbVersionBcd?.let { put("usbVersionBcd", "%04X".format(it)) }
        u.deviceVersionBcd?.let { put("deviceVersionBcd", "%04X".format(it)) }
        u.manufacturer?.let { put("manufacturer", it) }
        u.product?.let { put("product", it) }
        u.serial?.let { put("serial", it) }
        put("interfaces", buildJsonArray {
            u.interfaces.forEach { i ->
                add(buildJsonObject {
                    put("number", i.number)
                    put("alternate", i.alternate)
                    put("class", i.interfaceClass)
                    put("subclass", i.interfaceSubclass)
                    put("protocol", i.interfaceProtocol)
                    put("endpoints", buildJsonArray {
                        i.endpoints.forEach { e ->
                            add(buildJsonObject {
                                put("address", e.address)
                                put("direction", if (e.isIn) "in" else "out")
                                put("type", e.typeName)
                                put("attributes", e.attributes)
                                put("maxPacket", e.maxPacket)
                                put("interval", e.interval)
                            })
                        }
                    })
                })
            }
        })
        u.rawDescriptorsHex?.let { put("rawDescriptorsHex", it) }
        put("setup", u.setup)
    }

    fun parseUsb(o: JsonObject): UsbCapture = UsbCapture(
        vendorId = o.str("vendorId")?.toIntOrNull(16) ?: 0,
        productId = o.str("productId")?.toIntOrNull(16) ?: 0,
        deviceClass = o.int("deviceClass") ?: 0,
        deviceSubclass = o.int("deviceSubclass") ?: 0,
        deviceProtocol = o.int("deviceProtocol") ?: 0,
        usbVersionBcd = o.str("usbVersionBcd")?.toIntOrNull(16),
        deviceVersionBcd = o.str("deviceVersionBcd")?.toIntOrNull(16),
        manufacturer = o.str("manufacturer"), product = o.str("product"), serial = o.str("serial"),
        interfaces = (o["interfaces"] as? JsonArray).orEmpty().map { ie ->
            val i = ie.jsonObject
            UsbInterfaceCapture(
                number = i.int("number") ?: 0, alternate = i.int("alternate") ?: 0,
                interfaceClass = i.int("class") ?: 0, interfaceSubclass = i.int("subclass") ?: 0, interfaceProtocol = i.int("protocol") ?: 0,
                endpoints = (i["endpoints"] as? JsonArray).orEmpty().map { ee ->
                    val e = ee.jsonObject
                    UsbEndpointInfo(e.int("address") ?: 0, e.int("attributes") ?: 0, e.int("maxPacket") ?: 0, e.int("interval") ?: 0)
                },
            )
        },
        rawDescriptorsHex = o.str("rawDescriptorsHex"),
        setup = o.str("setup").orEmpty(),
    )

    // ---- lan.json -----------------------------------------------------------------------------

    fun lan(l: LanCapture): JsonObject = buildJsonObject {
        put("host", l.host)
        put("port", l.port)
        l.serviceType?.let { put("serviceType", it) }
        l.serviceName?.let { put("serviceName", it) }
        put("txt", buildJsonObject { l.txt.toSortedMap().forEach { (k, v) -> put(k, v) } })
        put("probes", buildJsonArray {
            l.probes.forEach { p ->
                add(buildJsonObject {
                    put("kind", p.kind)
                    put("target", p.target)
                    p.status?.let { put("status", it) }
                    put("headers", buildJsonObject { p.headers.toSortedMap().forEach { (k, v) -> put(k, v) } })
                    p.bodySample?.let { put("bodySample", it) }
                    put("bodyBytes", p.bodyBytes)
                    p.error?.let { put("error", it) }
                })
            }
        })
    }

    fun parseLan(o: JsonObject): LanCapture = LanCapture(
        host = o.str("host").orEmpty(), port = o.int("port") ?: 0,
        serviceType = o.str("serviceType"), serviceName = o.str("serviceName"),
        txt = (o["txt"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content },
        probes = (o["probes"] as? JsonArray).orEmpty().map { pe ->
            val p = pe.jsonObject
            LanProbe(
                kind = p.str("kind").orEmpty(), target = p.str("target").orEmpty(), status = p.int("status"),
                headers = (p["headers"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content },
                bodySample = p.str("bodySample"), bodyBytes = p.int("bodyBytes") ?: 0, error = p.str("error"),
            )
        },
    )

    // ---- device-info.json ---------------------------------------------------------------------

    fun deviceInfo(items: List<DeviceInfoEntry>): JsonObject = buildJsonObject {
        put("entries", buildJsonArray {
            items.forEach { e ->
                add(buildJsonObject {
                    put("source", e.source)
                    put("label", e.label)
                    e.text?.let { put("text", it) }
                    e.hex?.let { put("hex", it) }
                })
            }
        })
    }

    fun parseDeviceInfo(o: JsonObject): List<DeviceInfoEntry> = (o["entries"] as? JsonArray).orEmpty().map { e ->
        val x = e.jsonObject
        DeviceInfoEntry(x.str("source").orEmpty(), x.str("label").orEmpty(), x.str("text"), x.str("hex"))
    }

    // ---- frames.jsonl / markers.jsonl ---------------------------------------------------------

    fun frame(f: CaptureFrame): JsonObject = buildJsonObject {
        put("t", f.tMs)
        put("dir", if (f.direction == FrameDirection.IN) "in" else "out")
        put("ch", f.channel)
        put("hex", f.hex)
        if (f.redactions.isNotEmpty()) {
            put("redacted", buildJsonArray {
                f.redactions.forEach { r ->
                    add(buildJsonObject { put("off", r.offset); put("len", r.length); put("kind", r.kind) })
                }
            })
        }
    }

    fun parseFrame(o: JsonObject): CaptureFrame = CaptureFrame(
        tMs = o.long("t"),
        direction = if (o.str("dir") == "out") FrameDirection.OUT else FrameDirection.IN,
        channel = o.str("ch").orEmpty(),
        hex = o.str("hex").orEmpty(),
        redactions = (o["redacted"] as? JsonArray).orEmpty().map { re ->
            val r = re.jsonObject
            RedactedSpan(r.int("off") ?: 0, r.int("len") ?: 0, r.str("kind").orEmpty())
        },
    )

    fun marker(m: CaptureMarker): JsonObject = buildJsonObject {
        put("t", m.tMs)
        put("kind", m.kind)
        if (m.note.isNotEmpty()) put("note", m.note)
    }

    fun parseMarker(o: JsonObject): CaptureMarker = CaptureMarker(o.long("t"), o.str("kind").orEmpty(), o.str("note").orEmpty())

    // ---- helpers ------------------------------------------------------------------------------

    fun parseLines(text: String): List<JsonObject> = text.lineSequence().filter { it.isNotBlank() }
        .mapNotNull { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }.toList()

    fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
}

internal fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())
internal fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())
