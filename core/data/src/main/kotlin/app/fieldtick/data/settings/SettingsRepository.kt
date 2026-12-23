package app.fieldtick.data.settings

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.fieldtick.model.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Persistent [AppSettings] + [DeviceMemory] in one Preferences DataStore file.
 *
 * **One instance per process** (DataStore throws if two instances own the same file) — obtain it via
 * [app.fieldtick.data.FieldTickData]. A corrupt file is replaced with defaults instead of crashing.
 *
 * If a restore staged a settings snapshot ([pendingImport]), it is applied before the first read/write.
 */
class SettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val pendingImport: File? = null,
) {
    private val importMutex = Mutex()
    @Volatile private var importChecked = pendingImport == null

    private val prefs: Flow<Preferences> = dataStore.data
        .onStart { applyPendingImport() }
        .catch { e -> if (e is IOException) { Log.e(TAG, "Settings read failed; using defaults", e); emit(emptyPreferences()) } else throw e }

    /** Current settings; emits on every change (deduplicated). */
    val settings: Flow<AppSettings> = prefs.map(SettingsCodec::readSettings).distinctUntilChanged()

    /** Remembered device + per-device backgrounds. */
    val deviceMemory: Flow<DeviceMemory> = prefs.map(SettingsCodec::readDevice).distinctUntilChanged()

    suspend fun current(): AppSettings = settings.first()
    suspend fun currentDevice(): DeviceMemory = deviceMemory.first()

    /** Atomically transforms the settings. Returns the new value. */
    suspend fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        applyPendingImport()
        var result: AppSettings? = null
        dataStore.updateData { p ->
            val next = transform(SettingsCodec.readSettings(p))
            result = next
            p.toMutablePreferences().also { SettingsCodec.writeSettings(it, next) }.toPreferences()
        }
        return result!!
    }

    /** Atomically transforms the device memory. */
    suspend fun updateDevice(transform: (DeviceMemory) -> DeviceMemory): DeviceMemory {
        applyPendingImport()
        var result: DeviceMemory? = null
        dataStore.updateData { p ->
            val next = transform(SettingsCodec.readDevice(p))
            result = next
            p.toMutablePreferences().also { SettingsCodec.writeDevice(it, next) }.toPreferences()
        }
        return result!!
    }

    /**
     * Remembers the last connected detector. [driverId] (`"radiacode"`, `"scinticore"`, …) is stored when given;
     * when null, the previous driver id is kept only if [address] is the same device as before, otherwise it is
     * cleared (null reads as `"radiacode"`) — a different address must never inherit another detector's driver.
     */
    suspend fun rememberDevice(address: String, name: String?, driverId: String? = null) =
        updateDevice {
            it.copy(
                lastDeviceAddress = address,
                lastDeviceName = name ?: it.lastDeviceName,
                lastDeviceDriverId = driverId?.takeIf { d -> d.isNotBlank() }
                    ?: if (address == it.lastDeviceAddress) it.lastDeviceDriverId else null,
            )
        }

    /** Forgets the remembered detector (address, name and driver id); per-device backgrounds are kept. */
    suspend fun forgetDevice() =
        updateDevice { it.copy(lastDeviceAddress = null, lastDeviceName = null, lastDeviceDriverId = null) }

    suspend fun setAutoResume(enabled: Boolean) = updateDevice { it.copy(autoResume = enabled) }

    /** Stores the background captured with detector [serial] (its storage key: `"$driverId:$serial"` for non-RadiaCode drivers). */
    suspend fun saveBackground(serial: String, background: DeviceBackground) {
        require(serial.isNotBlank()) { "serial must not be blank" }
        updateDevice { it.copy(backgrounds = it.backgrounds + (serial to background)) }
    }

    suspend fun clearBackground(serial: String) = updateDevice { it.copy(backgrounds = it.backgrounds - serial) }

    /** Flow of string preferences whose key starts with [prefix] (applies any staged restore first). */
    internal fun observePrefixedStrings(prefix: String): Flow<Map<String, String>> =
        prefs.map { p ->
            buildMap {
                for ((key, value) in p.asMap()) {
                    if (key.name.startsWith(prefix) && value is String) {
                        put(key.name.removePrefix(prefix), value)
                    }
                }
            }
        }.distinctUntilChanged()

    internal suspend fun getStringPref(key: String): String? {
        applyPendingImport()
        return dataStore.data.first()[stringPreferencesKey(key)]
    }

    internal suspend fun putStringPref(key: String, value: String) {
        applyPendingImport()
        dataStore.updateData { p ->
            p.toMutablePreferences().also { it[stringPreferencesKey(key)] = value }.toPreferences()
        }
    }

    internal suspend fun removePref(key: String) {
        applyPendingImport()
        dataStore.updateData { p ->
            p.toMutablePreferences().also { it.remove(stringPreferencesKey(key)) }.toPreferences()
        }
    }

    /** Resets settings to defaults (device memory kept). */
    suspend fun resetSettings() = update { AppSettings() }

    /**
     * Portable JSON snapshot of every stored key (including unknown ones), for backups:
     * `{"format":1,"entries":{"key":{"t":"b|i|l|f|d|s|ss","v":…}}}`. Doubles/floats are stored as strings
     * to survive JSON round trips exactly.
     */
    suspend fun exportSnapshot(): String {
        applyPendingImport()
        val p = dataStore.data.first()
        val entries = JSONObject()
        for ((k, v) in p.asMap()) {
            val e = JSONObject()
            when (v) {
                is Boolean -> e.put("t", "b").put("v", v)
                is Int -> e.put("t", "i").put("v", v)
                is Long -> e.put("t", "l").put("v", v.toString())
                is Float -> e.put("t", "f").put("v", v.toString())
                is Double -> e.put("t", "d").put("v", v.toString())
                is String -> e.put("t", "s").put("v", v)
                is Set<*> -> e.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                else -> continue // ByteArray etc. are not used by FieldTick
            }
            entries.put(k.name, e)
        }
        return JSONObject().put("format", SNAPSHOT_FORMAT).put("entries", entries).toString()
    }

    /** Replaces all stored keys with [json] (from [exportSnapshot]). Malformed entries are skipped. */
    suspend fun importSnapshot(json: String) {
        val root = JSONObject(json)
        val entries = root.optJSONObject("entries") ?: JSONObject()
        dataStore.updateData {
            val p = emptyPreferences().toMutablePreferences()
            for (name in entries.keys()) {
                val e = entries.optJSONObject(name) ?: continue
                runCatching {
                    when (e.getString("t")) {
                        "b" -> p[booleanPreferencesKey(name)] = e.getBoolean("v")
                        "i" -> p[intPreferencesKey(name)] = e.getInt("v")
                        "l" -> p[longPreferencesKey(name)] = e.getString("v").toLong()
                        "f" -> p[floatPreferencesKey(name)] = e.getString("v").toFloat()
                        "d" -> p[doublePreferencesKey(name)] = e.getString("v").toDouble()
                        "s" -> p[stringPreferencesKey(name)] = e.getString("v")
                        "ss" -> {
                            val arr = e.getJSONArray("v")
                            p[stringSetPreferencesKey(name)] = (0 until arr.length()).mapTo(LinkedHashSet()) { arr.getString(it) }
                        }
                    }
                }.onFailure { Log.w(TAG, "Skipping bad settings entry '$name'", it) }
            }
            p.toPreferences()
        }
    }

    private suspend fun applyPendingImport() {
        if (importChecked) return
        importMutex.withLock {
            if (importChecked) return
            val f = pendingImport
            if (f != null && f.exists()) {
                try {
                    importSnapshot(f.readText())
                    Log.i(TAG, "Restored settings from backup")
                } catch (e: Exception) {
                    Log.e(TAG, "Could not import restored settings; keeping current", e)
                }
                f.delete()
            }
            importChecked = true
        }
    }

    companion object {
        private const val TAG = "SettingsRepository"
        const val FILE_NAME = "fieldtick_settings"
        const val SNAPSHOT_FORMAT = 1

        /** Creates the process-wide DataStore. Call exactly once per process (see class doc). */
        fun createDataStore(context: Context, scope: CoroutineScope, fileName: String = FILE_NAME): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { e ->
                    Log.e(TAG, "Settings file corrupt; resetting to defaults", e)
                    emptyPreferences()
                },
                scope = scope,
                produceFile = { context.applicationContext.preferencesDataStoreFile(fileName) },
            )
    }
}
