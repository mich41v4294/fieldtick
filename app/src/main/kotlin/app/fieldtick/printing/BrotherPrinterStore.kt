package app.fieldtick.printing

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A printer the user set up. Stays on the phone (not part of backups or exports): the address of a printer is a local
 * network detail. [host] / [port] for Wi-Fi and LAN, [btAddress] / [btName] for Bluetooth.
 */
data class BrotherPrinter(
    val id: String,
    val name: String,
    val model: BrotherModel,
    val link: LinkKind,
    val host: String = "",
    val port: Int = BrotherModel.RAW_PORT,
    val btAddress: String = "",
    val btName: String = "",
    /** Stock the user usually prints on (a `BrotherMedia` id); null = whatever the printer reports as loaded. */
    val defaultMediaId: String? = null,
    /** "Text comes out upside down": turn every label by 180 degrees. */
    val rotate180: Boolean = false,
) {
    /** Where it is reached, for display only. */
    val address: String get() = if (link == LinkKind.WIFI_TCP) (if (port == BrotherModel.RAW_PORT) host else "$host:$port") else btName.ifBlank { btAddress }
}

/** JSON (de)serialisation of the printer list, separate from Android storage so it is unit-testable. */
internal object BrotherPrinterCodec {
    fun encode(list: List<BrotherPrinter>): String = JSONArray().also { arr ->
        for (p in list) arr.put(
            JSONObject()
                .put("id", p.id).put("name", p.name).put("model", p.model.name).put("link", p.link.name)
                .put("host", p.host).put("port", p.port).put("btAddress", p.btAddress).put("btName", p.btName)
                .put("defaultMediaId", p.defaultMediaId ?: JSONObject.NULL).put("rotate180", p.rotate180),
        )
    }.toString()

    fun decode(json: String?): List<BrotherPrinter> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val model = runCatching { BrotherModel.valueOf(o.getString("model")) }.getOrNull() ?: return@mapNotNull null
                val link = runCatching { LinkKind.valueOf(o.getString("link")) }.getOrNull() ?: return@mapNotNull null
                BrotherPrinter(
                    id = o.getString("id"), name = o.optString("name", model.displayName), model = model, link = link,
                    host = o.optString("host"), port = o.optInt("port", BrotherModel.RAW_PORT),
                    btAddress = o.optString("btAddress"), btName = o.optString("btName"),
                    defaultMediaId = if (o.isNull("defaultMediaId")) null else o.optString("defaultMediaId").ifBlank { null },
                    rotate180 = o.optBoolean("rotate180"),
                )
            }
        }.getOrDefault(emptyList())
    }
}

/** Parsing of what the user types for a Wi-Fi printer: `192.168.1.50`, `printer.local`, `10.0.0.7:9100`. */
object PrinterAddress {
    private val hostRe = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$")

    /** (host, port) or null when [text] is not a usable address. A bare IPv6 address is not supported. */
    fun parse(text: String): Pair<String, Int>? {
        val t = text.trim()
        if (t.isEmpty() || t.contains("://") || t.contains('/') || t.contains(' ')) return null
        val colon = t.lastIndexOf(':')
        if (colon >= 0 && t.indexOf(':') != colon) return null // IPv6
        val host = if (colon >= 0) t.substring(0, colon) else t
        val port = if (colon >= 0) t.substring(colon + 1).toIntOrNull() ?: return null else BrotherModel.RAW_PORT
        if (port !in 1..65535 || !hostRe.matches(host) || host.contains("..")) return null
        // A dotted-quad must be a real IPv4 address (so "300.1.1.1" is refused).
        if (host.all { it.isDigit() || it == '.' }) {
            val parts = host.split('.')
            if (parts.size != 4 || parts.any { it.isEmpty() || it.toIntOrNull()?.let { n -> n in 0..255 } != true }) return null
        }
        return host to port
    }
}

/** Persistent list of configured printers plus the default one. Small, synchronous, process-wide. */
class BrotherPrinterStore(private val prefs: KeyValueStore) {
    constructor(context: Context) : this(SharedPreferencesKeyValueStore.open(context, PrefsFiles.BROTHER_PRINTERS))

    private val _printers = MutableStateFlow(BrotherPrinterCodec.decode(prefs.getString(KEY_LIST, null)))
    private val _defaultId = MutableStateFlow(prefs.getString(KEY_DEFAULT, null))

    val printers: StateFlow<List<BrotherPrinter>> = _printers
    val defaultId: StateFlow<String?> = _defaultId

    @Synchronized
    fun add(printer: BrotherPrinter): BrotherPrinter {
        val p = printer.copy(id = printer.id.ifBlank { UUID.randomUUID().toString() })
        save(_printers.value.filterNot { it.id == p.id } + p)
        if (_defaultId.value == null || _printers.value.size == 1) setDefault(p.id)
        return p
    }

    @Synchronized
    fun update(id: String, transform: (BrotherPrinter) -> BrotherPrinter) {
        save(_printers.value.map { if (it.id == id) transform(it).copy(id = id) else it })
    }

    @Synchronized
    fun remove(id: String) {
        save(_printers.value.filterNot { it.id == id })
        if (_defaultId.value == id) setDefault(_printers.value.firstOrNull()?.id)
    }

    @Synchronized
    fun setDefault(id: String?) {
        prefs.edit { if (id == null) remove(KEY_DEFAULT) else putString(KEY_DEFAULT, id) }
        _defaultId.value = id
    }

    fun get(id: String): BrotherPrinter? = _printers.value.firstOrNull { it.id == id }

    private fun save(list: List<BrotherPrinter>) {
        prefs.edit { putString(KEY_LIST, BrotherPrinterCodec.encode(list)) }
        _printers.value = list
    }

    companion object {
        private const val KEY_LIST = "printers"
        private const val KEY_DEFAULT = "default"
    }
}
