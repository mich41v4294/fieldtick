package app.fieldtick.data.settings

import app.fieldtick.data.JsonGuard
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseLogConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.model.SharingConfig
import app.fieldtick.model.SoundMode
import app.fieldtick.model.SoundProfileIds
import app.fieldtick.model.SoundProfiles
import app.fieldtick.model.WatchConfig
import app.fieldtick.model.WatchSpeakerMode
import org.json.JSONArray
import org.json.JSONObject

/** One differing field between the current [AppSettings] and an imported snapshot. */
data class SettingsDiffEntry(
    val section: String,
    val key: String,
    val before: String,
    val after: String,
)

/** Parsed `fieldtick.app-settings` v1 envelope. */
data class AppSettingsSnapshot(
    val version: Int,
    val createdAtWallMs: Long,
    val appVersion: String,
    val settings: AppSettings,
    /** Raw section/key pairs present in the file (lets UI highlight only fields included in the file). */
    val includedKeys: Set<String>,
    /** Any secret-like or unknown keys that were ignored on import. */
    val ignoredKeys: List<String> = emptyList(),
)

/**
 * Portable JSON codec for `fieldtick.app-settings` v1 (app preferences only — never secrets,
 * OAuth/Drive credentials, device addresses, or per-device backgrounds).
 *
 * File extension convention: `.fieldtick-app-settings.json` (or plain `.json`).
 */
object AppSettingsJson {
    const val SCHEMA = "fieldtick.app-settings"
    const val VERSION = 1
    const val FILE_EXTENSION = "fieldtick-app-settings.json"
    const val MAX_BYTES = 256 * 1024

    /** The real file nests four levels (root, settings, section, list); more is hostile (StackOverflowError in org.json). */
    private const val MAX_DEPTH = 12

    private val SECRET_KEY_TOKENS = listOf(
        "secret", "token", "password", "passwd", "oauth", "credential",
        "apikey", "api_key", "privatekey", "private_key", "cookie", "auth",
        "lastaddress", "deviceaddress", "macaddress", "bleaddress",
    )

    fun isSecretLikeKey(key: String): Boolean {
        val lower = key.lowercase()
        return SECRET_KEY_TOKENS.any { lower.contains(it) }
    }

    /** Encodes [settings] as pretty-printed `fieldtick.app-settings` v1 JSON. */
    fun encode(
        settings: AppSettings,
        createdAtWallMs: Long = System.currentTimeMillis(),
        appVersion: String = "",
    ): String {
        val alarm = JSONObject()
            .put("doseRateNotice", settings.alarm.doseRateNotice)
            .put("doseRateWarning", settings.alarm.doseRateWarning)
            .put("doseRateDanger", settings.alarm.doseRateDanger)
            .put("relativeEnabled", settings.alarm.relativeEnabled)
            .put("relativeInteresting", settings.alarm.relativeInteresting)
            .put("relativeHot", settings.alarm.relativeHot)
            .put("hotspotEnabled", settings.alarm.hotspotEnabled)
            .put("hotspotSigma", settings.alarm.hotspotSigma)
            .put("sessionDoseEnabled", settings.alarm.sessionDoseEnabled)
            .put("sessionDoseMicroSv", settings.alarm.sessionDoseMicroSv)
            .put("noDataWarnMs", settings.alarm.noDataWarnMs)
            .put("noDataAlarmMs", settings.alarm.noDataAlarmMs)
            .put("connectionAlertsEnabled", settings.alarm.connectionAlertsEnabled)
            .put("connectionAlertsOnWatch", settings.alarm.connectionAlertsOnWatch)
            .put("connectionReAlertMs", settings.alarm.connectionReAlertMs)
            .put("announceReconnect", settings.alarm.announceReconnect)
            .put("detectorBatteryWarnPct", settings.alarm.detectorBatteryWarnPct)
            .put("detectorBatteryCriticalPct", settings.alarm.detectorBatteryCriticalPct)
            .put("phoneBatteryWarnPct", settings.alarm.phoneBatteryWarnPct)
            .put("phoneBatteryCriticalPct", settings.alarm.phoneBatteryCriticalPct)
            .put("writeDeviceAlarms", settings.alarm.writeDeviceAlarms)
            .put("peakLocatorAvailable", settings.alarm.peakLocatorAvailable)
            .put("peakLocatorEnabled", settings.alarm.peakLocatorEnabled)
            .put("peakLocatorSpeak", settings.alarm.peakLocatorSpeak)

        val audio = JSONObject()
            .put("soundMode", settings.audio.soundMode.name)
            .put("volume", settings.audio.volume.toDouble())
            .put("announceEnabled", settings.audio.announceEnabled)
            .put("announceIntervalS", settings.audio.announceIntervalS)
            .put("announceMinChangePct", settings.audio.announceMinChangePct)
            .put("announceItems", JSONArray(settings.audio.announceItems.sortedBy { it.ordinal }.map { it.name }))
            .put("headsetButtonAnnounces", settings.audio.headsetButtonAnnounces)
            .put("alarmsOnPhoneSpeaker", settings.audio.alarmsOnPhoneSpeaker)
            .put("speechRate", settings.audio.speechRate.toDouble())
            .put("soundProfile", settings.audio.soundProfile)
            .put("soundProfiles", settings.audio.soundProfiles)
        settings.audio.ttsLanguageTag?.takeIf { it.isNotBlank() }?.let { audio.put("ttsLanguageTag", it) }

        val display = JSONObject()
            .put("hero", settings.display.hero.name)
            .put("doseRateUnit", settings.display.doseRateUnit.name)
            .put("sunlightMode", settings.display.sunlightMode)
            .put("gloveMode", settings.display.gloveMode)
            .put("keepScreenOn", settings.display.keepScreenOn)
            .put("dynamicColor", settings.display.dynamicColor)
            .put("appearance", settings.display.appearance.name)
            .put("pictureInPicture", settings.display.pictureInPicture)
            .put("valueDisplay", settings.display.valueDisplay.name)

        val watch = JSONObject()
            .put("hapticGeiger", settings.watch.hapticGeiger)
            .put("relayHz", settings.watch.relayHz)
            .put("speaker", settings.watch.speaker.name)

        val map = JSONObject()
            .put("style", settings.map.style.name)
            .put("heatCellMeters", settings.map.heatCellMeters)
            .put("recordTrack", settings.map.recordTrack)
            .put("spectraAlongWalk", settings.map.spectraAlongWalk)
            .put("spectraIntervalS", settings.map.spectraIntervalS)

        val sharing = JSONObject()
            .put("privateByDefault", settings.sharing.privateByDefault)
            .put("sharePrivateFindsViaMqtt", settings.sharing.sharePrivateFindsViaMqtt)
            .put("blurMeters", settings.sharing.blurMeters)
            .put("observerName", settings.sharing.observerName)
            .put("trimStartEndMeters", settings.sharing.trimStartEndMeters)
            .put("trimStartEndMinutes", settings.sharing.trimStartEndMinutes)

        val doseLog = JSONObject()
            .put("startDate", settings.doseLog.startDate)
            .put("includeImported", settings.doseLog.includeImported)
            .put("backgroundMicroSvH", settings.doseLog.backgroundMicroSvH)
            .put("dayLevelMicroSv", settings.doseLog.dayLevelMicroSv)
            .put("monthLevelMicroSv", settings.doseLog.monthLevelMicroSv)
            .put("yearLevelMicroSv", settings.doseLog.yearLevelMicroSv)

        val root = JSONObject()
            .put("schema", SCHEMA)
            .put("version", VERSION)
            .put("createdAtWallMs", createdAtWallMs)
            .put("appVersion", appVersion)
            .put(
                "settings",
                JSONObject()
                    .put("alarm", alarm)
                    .put("audio", audio)
                    .put("display", display)
                    .put("watch", watch)
                    .put("map", map)
                    .put("sharing", sharing)
                    .put("doseLog", doseLog),
            )
        return root.toString(2)
    }

    /** True if [text] looks like a `fieldtick.app-settings` envelope. */
    fun matches(text: String): Boolean {
        val trimmed = text.removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("{")) return false
        return runCatching {
            val root = JSONObject(trimmed)
            val schema = root.optString("schema").ifBlank { root.optString("format") }
            schema == SCHEMA
        }.getOrDefault(false)
    }

    /**
     * Decodes a `fieldtick.app-settings` v1 JSON string, merging present fields on top of [base].
     * Secret-like and unknown keys are ignored and reported in [AppSettingsSnapshot.ignoredKeys].
     */
    fun decode(text: String, base: AppSettings = AppSettings()): AppSettingsSnapshot {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "App settings file exceeds $MAX_BYTES bytes" }
        val root = try {
            JsonGuard.parseObject(text.removePrefix("\uFEFF"), MAX_DEPTH)
        } catch (e: Exception) {
            throw IllegalArgumentException("Not a valid JSON object", e)
        }
        val schema = root.optString("schema").ifBlank { root.optString("format") }
        require(schema == SCHEMA) { "Not a FieldTick app settings file" }
        val version = root.optInt("version", 0)
        require(version in 1..VERSION) { "Unsupported app settings version: $version" }

        val ignored = ArrayList<String>()
        val included = LinkedHashSet<String>()

        root.keys().forEach { k ->
            if (isSecretLikeKey(k)) ignored += k
        }

        val s = root.optJSONObject("settings") ?: throw IllegalArgumentException("Missing 'settings' object")
        s.keys().forEach { k ->
            if (isSecretLikeKey(k) || k !in ALLOWED_SECTIONS) ignored += "settings.$k"
        }

        fun checkSection(sectionName: String, allowed: Set<String>): JSONObject? {
            val o = s.optJSONObject(sectionName) ?: return null
            o.keys().forEach { k ->
                if ("$sectionName.$k" in RETIRED_KEYS) return@forEach
                if (isSecretLikeKey(k) || k !in allowed) ignored += "$sectionName.$k"
                else included += "$sectionName.$k"
            }
            return o
        }

        val aObj = checkSection("alarm", ALARM_KEYS)
        val alarm = if (aObj == null) base.alarm else base.alarm.let { d ->
            AlarmConfig(
                doseRateNotice = aObj.posDouble("doseRateNotice", d.doseRateNotice),
                doseRateWarning = aObj.posDouble("doseRateWarning", d.doseRateWarning),
                doseRateDanger = aObj.posDouble("doseRateDanger", d.doseRateDanger),
                relativeEnabled = aObj.optBool("relativeEnabled", d.relativeEnabled),
                relativeInteresting = aObj.posDouble("relativeInteresting", d.relativeInteresting),
                relativeHot = aObj.posDouble("relativeHot", d.relativeHot),
                hotspotEnabled = aObj.optBool("hotspotEnabled", d.hotspotEnabled),
                hotspotSigma = aObj.posDouble("hotspotSigma", d.hotspotSigma),
                sessionDoseEnabled = aObj.optBool("sessionDoseEnabled", d.sessionDoseEnabled),
                sessionDoseMicroSv = aObj.posDouble("sessionDoseMicroSv", d.sessionDoseMicroSv),
                noDataWarnMs = aObj.posLong("noDataWarnMs", d.noDataWarnMs),
                noDataAlarmMs = aObj.posLong("noDataAlarmMs", d.noDataAlarmMs),
                connectionAlertsEnabled = aObj.optBool("connectionAlertsEnabled", d.connectionAlertsEnabled),
                connectionAlertsOnWatch = aObj.optBool("connectionAlertsOnWatch", d.connectionAlertsOnWatch),
                connectionReAlertMs = aObj.optLong("connectionReAlertMs", d.connectionReAlertMs).takeIf { it >= 0 } ?: d.connectionReAlertMs,
                announceReconnect = aObj.optBool("announceReconnect", d.announceReconnect),
                detectorBatteryWarnPct = aObj.optIntIn("detectorBatteryWarnPct", d.detectorBatteryWarnPct, 0, 100),
                detectorBatteryCriticalPct = aObj.optIntIn("detectorBatteryCriticalPct", d.detectorBatteryCriticalPct, 0, 100),
                phoneBatteryWarnPct = aObj.optIntIn("phoneBatteryWarnPct", d.phoneBatteryWarnPct, 0, 100),
                phoneBatteryCriticalPct = aObj.optIntIn("phoneBatteryCriticalPct", d.phoneBatteryCriticalPct, 0, 100),
                writeDeviceAlarms = aObj.optBool("writeDeviceAlarms", d.writeDeviceAlarms),
                peakLocatorAvailable = aObj.optBool("peakLocatorAvailable", d.peakLocatorAvailable),
                peakLocatorEnabled = aObj.optBool("peakLocatorEnabled", d.peakLocatorEnabled),
                peakLocatorSpeak = aObj.optBool("peakLocatorSpeak", d.peakLocatorSpeak),
            )
        }

        val uObj = checkSection("audio", AUDIO_KEYS)
        val audio = if (uObj == null) base.audio else base.audio.let { d ->
            val items = uObj.optJSONArray("announceItems")?.let { arr ->
                val out = LinkedHashSet<AnnounceItem>()
                for (i in 0 until arr.length()) {
                    val name = arr.optString(i)
                    AnnounceItem.entries.firstOrNull { it.name == name }?.let { out += it }
                }
                out
            } ?: d.announceItems
            val ttsLang = if (uObj.has("ttsLanguageTag")) {
                if (uObj.isNull("ttsLanguageTag")) null else uObj.optString("ttsLanguageTag").takeIf { it.isNotBlank() }
            } else d.ttsLanguageTag
            AudioConfig(
                soundMode = uObj.optEnum("soundMode", d.soundMode),
                volume = uObj.optFloatIn("volume", d.volume, 0f, 1f),
                announceEnabled = uObj.optBool("announceEnabled", d.announceEnabled),
                announceIntervalS = uObj.optIntPos("announceIntervalS", d.announceIntervalS),
                announceMinChangePct = uObj.optIntIn("announceMinChangePct", d.announceMinChangePct, 0, 10_000),
                announceItems = items,
                headsetButtonAnnounces = uObj.optBool("headsetButtonAnnounces", d.headsetButtonAnnounces),
                alarmsOnPhoneSpeaker = uObj.optBool("alarmsOnPhoneSpeaker", d.alarmsOnPhoneSpeaker),
                ttsLanguageTag = ttsLang,
                speechRate = uObj.optFloatIn("speechRate", d.speechRate, 0.25f, 4f),
                soundProfile = uObj.optString("soundProfile", d.soundProfile).takeIf { it in SoundProfileIds.builtIn } ?: d.soundProfile,
                soundProfiles = SoundProfiles.encode(SoundProfiles.decode(uObj.optString("soundProfiles", d.soundProfiles))),
            )
        }

        val dObj = checkSection("display", DISPLAY_KEYS)
        val display = if (dObj == null) base.display else base.display.let { d ->
            DisplayConfig(
                hero = dObj.optEnum("hero", d.hero),
                doseRateUnit = dObj.optEnum("doseRateUnit", d.doseRateUnit),
                sunlightMode = dObj.optBool("sunlightMode", d.sunlightMode),
                gloveMode = dObj.optBool("gloveMode", d.gloveMode),
                keepScreenOn = dObj.optBool("keepScreenOn", d.keepScreenOn),
                dynamicColor = dObj.optBool("dynamicColor", d.dynamicColor),
                appearance = dObj.optEnum("appearance", d.appearance),
                pictureInPicture = dObj.optBool("pictureInPicture", d.pictureInPicture),
                valueDisplay = dObj.optEnum("valueDisplay", d.valueDisplay),
            )
        }

        val wObj = checkSection("watch", WATCH_KEYS)
        val watch = if (wObj == null) base.watch else base.watch.let { d ->
            WatchConfig(
                hapticGeiger = wObj.optBool("hapticGeiger", d.hapticGeiger),
                relayHz = wObj.optIntIn("relayHz", d.relayHz, 1, 10),
                speaker = wObj.optEnum("speaker", d.speaker),
                speakerChangedAtMs = d.speakerChangedAtMs,
            )
        }

        val mObj = checkSection("map", MAP_KEYS)
        val map = if (mObj == null) base.map else base.map.let { d ->
            MapConfig(
                style = mObj.optEnum("style", d.style),
                heatCellMeters = mObj.optIntIn("heatCellMeters", d.heatCellMeters, 1, 1_000),
                recordTrack = mObj.optBool("recordTrack", d.recordTrack),
                spectraAlongWalk = mObj.optBool("spectraAlongWalk", d.spectraAlongWalk),
                spectraIntervalS = mObj.optIntIn("spectraIntervalS", d.spectraIntervalS, MapConfig.MIN_SPECTRA_INTERVAL_S, MapConfig.MAX_SPECTRA_INTERVAL_S),
            )
        }

        val shObj = checkSection("sharing", SHARING_KEYS)
        val sharing = if (shObj == null) base.sharing else base.sharing.let { d ->
            SharingConfig(
                privateByDefault = shObj.optBool("privateByDefault", d.privateByDefault),
                sharePrivateFindsViaMqtt = shObj.optBool("sharePrivateFindsViaMqtt", d.sharePrivateFindsViaMqtt),
                blurMeters = shObj.optIntIn("blurMeters", d.blurMeters, 0, 100_000),
                observerName = if (shObj.has("observerName") && !shObj.isNull("observerName")) {
                    shObj.optString("observerName").take(80)
                } else d.observerName,
                trimStartEndMeters = shObj.optIntIn("trimStartEndMeters", d.trimStartEndMeters, 0, 10_000),
                trimStartEndMinutes = shObj.optIntIn("trimStartEndMinutes", d.trimStartEndMinutes, 0, 120),
            )
        }

        val dlObj = checkSection("doseLog", DOSE_LOG_KEYS)
        val doseLog = if (dlObj == null) base.doseLog else base.doseLog.let { d ->
            DoseLogConfig(
                startDate = dlObj.optString("startDate", d.startDate).takeIf { it.isBlank() || runCatching { java.time.LocalDate.parse(it) }.isSuccess } ?: d.startDate,
                includeImported = dlObj.optBool("includeImported", d.includeImported),
                backgroundMicroSvH = dlObj.posDouble("backgroundMicroSvH", d.backgroundMicroSvH),
                dayLevelMicroSv = dlObj.nonNegDouble("dayLevelMicroSv", d.dayLevelMicroSv),
                monthLevelMicroSv = dlObj.nonNegDouble("monthLevelMicroSv", d.monthLevelMicroSv),
                yearLevelMicroSv = dlObj.nonNegDouble("yearLevelMicroSv", d.yearLevelMicroSv),
            )
        }

        return AppSettingsSnapshot(
            version = version,
            createdAtWallMs = root.optLong("createdAtWallMs", 0L),
            appVersion = root.optString("appVersion", ""),
            settings = AppSettings(alarm, audio, display, watch, map, sharing, doseLog),
            includedKeys = included,
            ignoredKeys = ignored,
        )
    }

    /** Computes a human-readable list of field differences between [current] and [incoming]. */
    fun diff(current: AppSettings, incoming: AppSettings): List<SettingsDiffEntry> {
        val out = ArrayList<SettingsDiffEntry>()
        fun cmp(section: String, key: String, before: Any?, after: Any?) {
            val b = before?.toString().orEmpty()
            val a = after?.toString().orEmpty()
            if (b != a) out += SettingsDiffEntry(section, key, b, a)
        }
        fun cmpSet(section: String, key: String, before: Set<*>, after: Set<*>) {
            val b = before.map { it.toString() }.sorted().joinToString(", ")
            val a = after.map { it.toString() }.sorted().joinToString(", ")
            if (b != a) out += SettingsDiffEntry(section, key, b, a)
        }
        cmp("alarm", "doseRateNotice", current.alarm.doseRateNotice, incoming.alarm.doseRateNotice)
        cmp("alarm", "doseRateWarning", current.alarm.doseRateWarning, incoming.alarm.doseRateWarning)
        cmp("alarm", "doseRateDanger", current.alarm.doseRateDanger, incoming.alarm.doseRateDanger)
        cmp("alarm", "relativeEnabled", current.alarm.relativeEnabled, incoming.alarm.relativeEnabled)
        cmp("alarm", "relativeInteresting", current.alarm.relativeInteresting, incoming.alarm.relativeInteresting)
        cmp("alarm", "relativeHot", current.alarm.relativeHot, incoming.alarm.relativeHot)
        cmp("alarm", "hotspotEnabled", current.alarm.hotspotEnabled, incoming.alarm.hotspotEnabled)
        cmp("alarm", "hotspotSigma", current.alarm.hotspotSigma, incoming.alarm.hotspotSigma)
        cmp("alarm", "sessionDoseEnabled", current.alarm.sessionDoseEnabled, incoming.alarm.sessionDoseEnabled)
        cmp("alarm", "sessionDoseMicroSv", current.alarm.sessionDoseMicroSv, incoming.alarm.sessionDoseMicroSv)
        cmp("alarm", "noDataWarnMs", current.alarm.noDataWarnMs, incoming.alarm.noDataWarnMs)
        cmp("alarm", "noDataAlarmMs", current.alarm.noDataAlarmMs, incoming.alarm.noDataAlarmMs)
        cmp("alarm", "connectionAlertsEnabled", current.alarm.connectionAlertsEnabled, incoming.alarm.connectionAlertsEnabled)
        cmp("alarm", "connectionAlertsOnWatch", current.alarm.connectionAlertsOnWatch, incoming.alarm.connectionAlertsOnWatch)
        cmp("alarm", "connectionReAlertMs", current.alarm.connectionReAlertMs, incoming.alarm.connectionReAlertMs)
        cmp("alarm", "announceReconnect", current.alarm.announceReconnect, incoming.alarm.announceReconnect)
        cmp("alarm", "detectorBatteryWarnPct", current.alarm.detectorBatteryWarnPct, incoming.alarm.detectorBatteryWarnPct)
        cmp("alarm", "detectorBatteryCriticalPct", current.alarm.detectorBatteryCriticalPct, incoming.alarm.detectorBatteryCriticalPct)
        cmp("alarm", "phoneBatteryWarnPct", current.alarm.phoneBatteryWarnPct, incoming.alarm.phoneBatteryWarnPct)
        cmp("alarm", "phoneBatteryCriticalPct", current.alarm.phoneBatteryCriticalPct, incoming.alarm.phoneBatteryCriticalPct)
        cmp("alarm", "writeDeviceAlarms", current.alarm.writeDeviceAlarms, incoming.alarm.writeDeviceAlarms)
        cmp("alarm", "peakLocatorAvailable", current.alarm.peakLocatorAvailable, incoming.alarm.peakLocatorAvailable)
        cmp("alarm", "peakLocatorEnabled", current.alarm.peakLocatorEnabled, incoming.alarm.peakLocatorEnabled)
        cmp("alarm", "peakLocatorSpeak", current.alarm.peakLocatorSpeak, incoming.alarm.peakLocatorSpeak)

        cmp("audio", "soundMode", current.audio.soundMode, incoming.audio.soundMode)
        cmp("audio", "volume", current.audio.volume, incoming.audio.volume)
        cmp("audio", "announceEnabled", current.audio.announceEnabled, incoming.audio.announceEnabled)
        cmp("audio", "announceIntervalS", current.audio.announceIntervalS, incoming.audio.announceIntervalS)
        cmp("audio", "announceMinChangePct", current.audio.announceMinChangePct, incoming.audio.announceMinChangePct)
        cmpSet("audio", "announceItems", current.audio.announceItems, incoming.audio.announceItems)
        cmp("audio", "headsetButtonAnnounces", current.audio.headsetButtonAnnounces, incoming.audio.headsetButtonAnnounces)
        cmp("audio", "alarmsOnPhoneSpeaker", current.audio.alarmsOnPhoneSpeaker, incoming.audio.alarmsOnPhoneSpeaker)
        cmp("audio", "ttsLanguageTag", current.audio.ttsLanguageTag, incoming.audio.ttsLanguageTag)
        cmp("audio", "speechRate", current.audio.speechRate, incoming.audio.speechRate)
        cmp("audio", "soundProfile", current.audio.soundProfile, incoming.audio.soundProfile)
        cmp("audio", "soundProfiles", current.audio.soundProfiles, incoming.audio.soundProfiles)

        cmp("display", "hero", current.display.hero, incoming.display.hero)
        cmp("display", "doseRateUnit", current.display.doseRateUnit, incoming.display.doseRateUnit)
        cmp("display", "sunlightMode", current.display.sunlightMode, incoming.display.sunlightMode)
        cmp("display", "gloveMode", current.display.gloveMode, incoming.display.gloveMode)
        cmp("display", "keepScreenOn", current.display.keepScreenOn, incoming.display.keepScreenOn)
        cmp("display", "dynamicColor", current.display.dynamicColor, incoming.display.dynamicColor)
        cmp("display", "appearance", current.display.appearance, incoming.display.appearance)
        cmp("display", "pictureInPicture", current.display.pictureInPicture, incoming.display.pictureInPicture)
        cmp("display", "valueDisplay", current.display.valueDisplay, incoming.display.valueDisplay)

        cmp("watch", "hapticGeiger", current.watch.hapticGeiger, incoming.watch.hapticGeiger)
        cmp("watch", "relayHz", current.watch.relayHz, incoming.watch.relayHz)
        cmp("watch", "speaker", current.watch.speaker, incoming.watch.speaker)

        cmp("map", "style", current.map.style, incoming.map.style)
        cmp("map", "heatCellMeters", current.map.heatCellMeters, incoming.map.heatCellMeters)
        cmp("map", "recordTrack", current.map.recordTrack, incoming.map.recordTrack)
        cmp("map", "spectraAlongWalk", current.map.spectraAlongWalk, incoming.map.spectraAlongWalk)
        cmp("map", "spectraIntervalS", current.map.spectraIntervalS, incoming.map.spectraIntervalS)

        cmp("sharing", "privateByDefault", current.sharing.privateByDefault, incoming.sharing.privateByDefault)
        cmp("sharing", "sharePrivateFindsViaMqtt", current.sharing.sharePrivateFindsViaMqtt, incoming.sharing.sharePrivateFindsViaMqtt)
        cmp("sharing", "blurMeters", current.sharing.blurMeters, incoming.sharing.blurMeters)
        cmp("sharing", "observerName", current.sharing.observerName, incoming.sharing.observerName)
        cmp("sharing", "trimStartEndMeters", current.sharing.trimStartEndMeters, incoming.sharing.trimStartEndMeters)
        cmp("sharing", "trimStartEndMinutes", current.sharing.trimStartEndMinutes, incoming.sharing.trimStartEndMinutes)

        cmp("doseLog", "startDate", current.doseLog.startDate, incoming.doseLog.startDate)
        cmp("doseLog", "includeImported", current.doseLog.includeImported, incoming.doseLog.includeImported)
        cmp("doseLog", "backgroundMicroSvH", current.doseLog.backgroundMicroSvH, incoming.doseLog.backgroundMicroSvH)
        cmp("doseLog", "dayLevelMicroSv", current.doseLog.dayLevelMicroSv, incoming.doseLog.dayLevelMicroSv)
        cmp("doseLog", "monthLevelMicroSv", current.doseLog.monthLevelMicroSv, incoming.doseLog.monthLevelMicroSv)
        cmp("doseLog", "yearLevelMicroSv", current.doseLog.yearLevelMicroSv, incoming.doseLog.yearLevelMicroSv)
        return out
    }

    private fun JSONObject.posDouble(key: String, default: Double): Double {
        if (!has(key)) return default
        val v = optDouble(key, Double.NaN)
        return if (v.isFinite() && v > 0.0) v else default
    }

    private fun JSONObject.posLong(key: String, default: Long): Long {
        if (!has(key)) return default
        val v = optLong(key, -1L)
        return if (v > 0L) v else default
    }

    private fun JSONObject.nonNegDouble(key: String, default: Double): Double {
        if (!has(key)) return default
        val v = optDouble(key, Double.NaN)
        return if (v.isFinite() && v >= 0.0) v else default
    }

    private fun JSONObject.optBool(key: String, default: Boolean): Boolean =
        if (has(key)) opt(key) as? Boolean ?: default else default

    private fun JSONObject.optIntIn(key: String, default: Int, min: Int, max: Int): Int {
        if (!has(key)) return default
        val raw = opt(key) as? Number ?: return default
        val d = raw.toDouble()
        if (!d.isFinite()) return default
        return d.toInt().coerceIn(min, max)
    }

    private fun JSONObject.optIntPos(key: String, default: Int): Int {
        if (!has(key)) return default
        val raw = opt(key) as? Number ?: return default
        val d = raw.toDouble()
        return if (d.isFinite() && d.toInt() > 0) d.toInt() else default
    }

    private fun JSONObject.optFloatIn(key: String, default: Float, min: Float, max: Float): Float {
        if (!has(key)) return default
        val raw = opt(key) as? Number ?: return default
        val f = raw.toFloat()
        return if (f.isFinite()) f.coerceIn(min, max) else default
    }

    private inline fun <reified E : Enum<E>> JSONObject.optEnum(key: String, default: E): E {
        if (!has(key)) return default
        val name = opt(key) as? String ?: return default
        return enumValues<E>().firstOrNull { it.name == name } ?: default
    }

    private val ALLOWED_SECTIONS = setOf("alarm", "audio", "display", "watch", "map", "sharing", "doseLog")
    private val ALARM_KEYS = setOf(
        "doseRateNotice", "doseRateWarning", "doseRateDanger",
        "relativeEnabled", "relativeInteresting", "relativeHot",
        "hotspotEnabled", "hotspotSigma", "sessionDoseEnabled", "sessionDoseMicroSv",
        "noDataWarnMs", "noDataAlarmMs", "connectionAlertsEnabled", "connectionAlertsOnWatch", "connectionReAlertMs", "announceReconnect",
        "detectorBatteryWarnPct", "detectorBatteryCriticalPct",
        "phoneBatteryWarnPct", "phoneBatteryCriticalPct", "writeDeviceAlarms",
        "peakLocatorAvailable", "peakLocatorEnabled", "peakLocatorSpeak",
    )
    private val AUDIO_KEYS = setOf(
        "soundMode", "volume", "announceEnabled", "announceIntervalS", "announceMinChangePct",
        "announceItems", "headsetButtonAnnounces", "alarmsOnPhoneSpeaker", "ttsLanguageTag", "speechRate",
        "soundProfile", "soundProfiles",
    )
    private val DISPLAY_KEYS = setOf("hero", "doseRateUnit", "sunlightMode", "gloveMode", "keepScreenOn", "dynamicColor", "appearance", "pictureInPicture", "valueDisplay")
    private val WATCH_KEYS = setOf("hapticGeiger", "relayHz", "speaker")
    private val MAP_KEYS = setOf("style", "heatCellMeters", "recordTrack", "spectraAlongWalk", "spectraIntervalS")
    private val SHARING_KEYS = setOf("privateByDefault", "sharePrivateFindsViaMqtt", "blurMeters", "observerName", "trimStartEndMeters", "trimStartEndMinutes")
    /** Keys of removed settings: old backups still carry them, so they are dropped without being reported as unknown. */
    private val RETIRED_KEYS = setOf("doseLog.includeStation")
    private val DOSE_LOG_KEYS = setOf(
        "startDate", "includeImported", "backgroundMicroSvH",
        "dayLevelMicroSv", "monthLevelMicroSv", "yearLevelMicroSv",
    )
}
