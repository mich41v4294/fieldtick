package app.fieldtick.prefs

import android.content.Context
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.CapabilitiesJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * A detector FieldTick has connected to, with what it supports — so Settings can say what applies while it is
 * disconnected. Keyed by its storage key; [name] is the display name ([detectorDisplayName]).
 */
data class KnownDetector(val storageKey: String, val name: String, val driverId: String, val capabilities: Capabilities)

interface KnownDetectorStore {
    /** The last connected detector (null after [forget] or before the first connection). */
    val last: StateFlow<KnownDetector?>
    fun remember(d: KnownDetector)
    fun get(storageKey: String): KnownDetector?
    /** Drops every remembered detector (Forget detector). */
    fun forget()
}

class InMemoryKnownDetectorStore(initial: KnownDetector? = null) : KnownDetectorStore {
    private val all = HashMap<String, KnownDetector>().apply { initial?.let { put(it.storageKey, it) } }
    private val _last = MutableStateFlow(initial)
    override val last: StateFlow<KnownDetector?> = _last.asStateFlow()
    override fun remember(d: KnownDetector) { all[d.storageKey] = d; _last.value = d }
    override fun get(storageKey: String): KnownDetector? = all[storageKey]
    override fun forget() { all.clear(); _last.value = null }
}

/** SharedPreferences: one JSON entry per storage key plus the key of the last one. Small, written once per connect. */
class PrefsKnownDetectorStore(private val prefs: KeyValueStore) : KnownDetectorStore {
    constructor(context: Context) : this(SharedPreferencesKeyValueStore.open(context, PrefsFiles.KNOWN_DETECTORS))

    private val _last = MutableStateFlow(prefs.getString(LAST, null)?.let(::get))
    override val last: StateFlow<KnownDetector?> = _last.asStateFlow()

    override fun remember(d: KnownDetector) {
        if (_last.value == d) return
        val o = JSONObject().put("key", d.storageKey).put("name", d.name).put("driver", d.driverId)
            .put("caps", CapabilitiesJson.encode(d.capabilities))
        prefs.edit {
            putString(PREFIX + d.storageKey, o.toString())
            putString(LAST, d.storageKey)
        }
        _last.value = d
    }

    override fun get(storageKey: String): KnownDetector? = prefs.getString(PREFIX + storageKey, null)?.let { s ->
        runCatching {
            val o = JSONObject(s)
            val caps = CapabilitiesJson.decode(o.getString("caps")) ?: return null
            KnownDetector(o.getString("key"), o.getString("name"), o.optString("driver"), caps)
        }.getOrNull()
    }

    override fun forget() {
        prefs.clear()
        _last.value = null
    }

    private companion object {
        const val PREFIX = "d:"
        const val LAST = "last"
    }
}

/**
 * The name the UI uses for a detector: its model when that already names the family ("AtomFast", "Raysid",
 * "KC761B"), else the driver's name plus the model ("RadiaCode RC-110"). Never a hard-coded vendor.
 */
fun detectorDisplayName(driverDisplayName: String?, model: String?): String {
    val family = driverDisplayName?.substringBefore(" (")?.trim().orEmpty()
    val m = model?.trim().orEmpty()
    return when {
        m.isEmpty() -> family
        family.isEmpty() -> m
        m.contains(family.substringBefore(' '), ignoreCase = true) -> m
        else -> "$family $m"
    }
}
