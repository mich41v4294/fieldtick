package app.fieldtick.integrations

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.fieldtick.integration.mqtt.MqttConfig
import app.fieldtick.integration.mqtt.MqttProtocolVersion
import app.fieldtick.integration.mqtt.TlsMode
import app.fieldtick.integration.schema.IntegrationIds
import app.fieldtick.integration.schema.PrivacyOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

/**
 * Dedicated DataStore for integration preferences (separate from `fieldtick_settings` so they are
 * excluded from portable backups). Secrets live in [MqttCredentialStore] encrypted with Keystore AES-GCM.
 */
class IntegrationPrefsStore internal constructor(private val store: DataStore<Preferences>) {

    val prefs: Flow<IntegrationPrefs> = store.data
        .catch { emit(emptyPreferences()) }
        .map(::read)
        .distinctUntilChanged()

    suspend fun current(): IntegrationPrefs = ensureIdentity(prefs.first())

    suspend fun ensureIdentity(): IntegrationPrefs {
        var result: IntegrationPrefs? = null
        store.edit { p ->
            val cur = read(p)
            val next = ensureIdentity(cur)
            write(p, next)
            result = next
        }
        return result!!
    }

    suspend fun update(transform: (IntegrationPrefs) -> IntegrationPrefs): IntegrationPrefs {
        var result: IntegrationPrefs? = null
        store.edit { p ->
            val next = transform(ensureIdentity(read(p)))
            write(p, next)
            result = next
        }
        return result!!
    }

    private fun ensureIdentity(p: IntegrationPrefs): IntegrationPrefs {
        if (p.installSalt.isNotBlank() && p.phoneDeviceId.isNotBlank()) return p
        val salt = p.installSalt.ifBlank { randomSalt() }
        val phoneId = p.phoneDeviceId.ifBlank { IntegrationIds.phoneDeviceId(salt) }
        return p.copy(installSalt = salt, phoneDeviceId = phoneId)
    }

    private fun read(p: Preferences): IntegrationPrefs = IntegrationPrefs(
        installSalt = p[SALT].orEmpty(),
        phoneDeviceId = p[PHONE_ID].orEmpty(),
        broadcast = BroadcastConfig(
            enabled = p[BC_ENABLED] ?: false,
            deliveryMode = enumOrDefault(p[BC_MODE], BroadcastDeliveryMode.ALLOW_LIST),
            allowedPackages = p[BC_PACKAGES] ?: emptySet(),
            minIntervalMs = (p[BC_INTERVAL_MS] ?: 1_000L).coerceAtLeast(0L),
            emitReadings = p[BC_READINGS] ?: true,
            emitAlarms = p[BC_ALARMS] ?: true,
            emitSessions = p[BC_SESSIONS] ?: true,
            emitFinds = p[BC_FINDS] ?: false,
            privacy = PrivacyOptions(
                includeSerial = p[BC_SERIAL] ?: false,
                includeLocation = p[BC_LOCATION] ?: false,
                locationCoarsenMeters = (p[BC_COARSEN_M] ?: PrivacyOptions.DEFAULT_COARSEN_M).coerceAtLeast(0),
            ),
        ),
        mqtt = MqttPrefsConfig(
            enabled = p[MQ_ENABLED] ?: false,
            host = p[MQ_HOST].orEmpty(),
            port = (p[MQ_PORT] ?: 8883).coerceIn(1, 65535),
            protocolVersion = enumOrDefault(p[MQ_PROTOCOL], MqttProtocolVersion.V5),
            tlsMode = enumOrDefault(p[MQ_TLS_MODE], TlsMode.SYSTEM_CA),
            pinnedSha256 = p[MQ_PIN_SHA256].orEmpty(),
            clientId = p[MQ_CLIENT_ID].orEmpty(),
            baseTopic = p[MQ_BASE_TOPIC].orEmpty(),
            qos = (p[MQ_QOS] ?: 1).coerceIn(0, 1),
            retainState = p[MQ_RETAIN] ?: true,
            minReadingIntervalMs = (p[MQ_INTERVAL_MS] ?: 1_000L).coerceAtLeast(0L),
            publishReadings = p[MQ_READINGS] ?: true,
            publishAlarms = p[MQ_ALARMS] ?: true,
            publishSessions = p[MQ_SESSIONS] ?: true,
            publishFinds = p[MQ_FINDS] ?: false,
            haDiscoveryEnabled = p[MQ_HA_ENABLED] ?: true,
            haDiscoveryPrefix = p[MQ_HA_PREFIX]?.takeIf { it.isNotBlank() } ?: MqttConfig.DEFAULT_HA_PREFIX,
            haExpireAfterSeconds = (p[MQ_HA_EXPIRE_S] ?: MqttConfig.DEFAULT_HA_EXPIRE_AFTER_S).coerceAtLeast(10),
            privacy = PrivacyOptions(
                includeSerial = p[MQ_SERIAL] ?: false,
                includeLocation = p[MQ_LOCATION] ?: false,
                locationCoarsenMeters = (p[MQ_COARSEN_M] ?: PrivacyOptions.DEFAULT_COARSEN_M).coerceAtLeast(0),
            ),
        ),
        haDiscoveryTopics = p[MQ_HA_TOPICS] ?: emptySet(),
    )

    private fun write(p: androidx.datastore.preferences.core.MutablePreferences, v: IntegrationPrefs) {
        p[SALT] = v.installSalt
        p[PHONE_ID] = v.phoneDeviceId
        with(v.broadcast) {
            p[BC_ENABLED] = enabled
            p[BC_MODE] = deliveryMode.name
            p[BC_PACKAGES] = allowedPackages
            p[BC_INTERVAL_MS] = minIntervalMs
            p[BC_READINGS] = emitReadings
            p[BC_ALARMS] = emitAlarms
            p[BC_SESSIONS] = emitSessions
            p[BC_FINDS] = emitFinds
            p[BC_SERIAL] = privacy.includeSerial
            p[BC_LOCATION] = privacy.includeLocation
            p[BC_COARSEN_M] = privacy.locationCoarsenMeters
        }
        with(v.mqtt) {
            p[MQ_ENABLED] = enabled
            p[MQ_HOST] = host
            p[MQ_PORT] = port
            p[MQ_PROTOCOL] = protocolVersion.name
            p[MQ_TLS_MODE] = tlsMode.name
            p[MQ_PIN_SHA256] = pinnedSha256
            p[MQ_CLIENT_ID] = clientId
            p[MQ_BASE_TOPIC] = baseTopic
            p[MQ_QOS] = qos
            p[MQ_RETAIN] = retainState
            p[MQ_INTERVAL_MS] = minReadingIntervalMs
            p[MQ_READINGS] = publishReadings
            p[MQ_ALARMS] = publishAlarms
            p[MQ_SESSIONS] = publishSessions
            p[MQ_FINDS] = publishFinds
            p[MQ_HA_ENABLED] = haDiscoveryEnabled
            p[MQ_HA_PREFIX] = haDiscoveryPrefix
            p[MQ_HA_EXPIRE_S] = haExpireAfterSeconds
            p[MQ_SERIAL] = privacy.includeSerial
            p[MQ_LOCATION] = privacy.includeLocation
            p[MQ_COARSEN_M] = privacy.locationCoarsenMeters
        }
        p[MQ_HA_TOPICS] = v.haDiscoveryTopics
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == raw } ?: default

    private fun randomSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val FILE_NAME = "fieldtick_integrations"
        private val SALT = stringPreferencesKey("identity.installSalt")
        private val PHONE_ID = stringPreferencesKey("identity.phoneDeviceId")

        private val BC_ENABLED = booleanPreferencesKey("bc.enabled")
        private val BC_MODE = stringPreferencesKey("bc.mode")
        private val BC_PACKAGES = stringSetPreferencesKey("bc.packages")
        private val BC_INTERVAL_MS = longPreferencesKey("bc.intervalMs")
        private val BC_READINGS = booleanPreferencesKey("bc.readings")
        private val BC_ALARMS = booleanPreferencesKey("bc.alarms")
        private val BC_SESSIONS = booleanPreferencesKey("bc.sessions")
        private val BC_FINDS = booleanPreferencesKey("bc.finds")
        private val BC_SERIAL = booleanPreferencesKey("bc.includeSerial")
        private val BC_LOCATION = booleanPreferencesKey("bc.includeLocation")
        private val BC_COARSEN_M = intPreferencesKey("bc.coarsenMeters")

        private val MQ_ENABLED = booleanPreferencesKey("mq.enabled")
        private val MQ_HOST = stringPreferencesKey("mq.host")
        private val MQ_PORT = intPreferencesKey("mq.port")
        private val MQ_PROTOCOL = stringPreferencesKey("mq.protocol")
        private val MQ_TLS_MODE = stringPreferencesKey("mq.tlsMode")
        private val MQ_PIN_SHA256 = stringPreferencesKey("mq.pinnedSha256")
        private val MQ_CLIENT_ID = stringPreferencesKey("mq.clientId")
        private val MQ_BASE_TOPIC = stringPreferencesKey("mq.baseTopic")
        private val MQ_QOS = intPreferencesKey("mq.qos")
        private val MQ_RETAIN = booleanPreferencesKey("mq.retain")
        private val MQ_INTERVAL_MS = longPreferencesKey("mq.intervalMs")
        private val MQ_READINGS = booleanPreferencesKey("mq.readings")
        private val MQ_ALARMS = booleanPreferencesKey("mq.alarms")
        private val MQ_SESSIONS = booleanPreferencesKey("mq.sessions")
        private val MQ_FINDS = booleanPreferencesKey("mq.finds")
        private val MQ_HA_ENABLED = booleanPreferencesKey("mq.haEnabled")
        private val MQ_HA_PREFIX = stringPreferencesKey("mq.haPrefix")
        private val MQ_HA_EXPIRE_S = intPreferencesKey("mq.haExpireS")
        private val MQ_SERIAL = booleanPreferencesKey("mq.includeSerial")
        private val MQ_LOCATION = booleanPreferencesKey("mq.includeLocation")
        private val MQ_COARSEN_M = intPreferencesKey("mq.coarsenMeters")
        private val MQ_HA_TOPICS = stringSetPreferencesKey("mq.haTopics")

        @Volatile private var instance: IntegrationPrefsStore? = null

        fun get(context: Context): IntegrationPrefsStore = instance ?: synchronized(this) {
            instance ?: create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { instance = it }
        }

        fun create(context: Context, scope: CoroutineScope, fileName: String = FILE_NAME): IntegrationPrefsStore =
            IntegrationPrefsStore(
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = scope,
                ) { context.applicationContext.preferencesDataStoreFile(fileName) },
            )
    }
}
