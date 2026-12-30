package app.fieldtick.data.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseLogConfig
import app.fieldtick.model.MapConfig
import app.fieldtick.model.SharingConfig
import app.fieldtick.model.SoundProfileIds
import app.fieldtick.model.SoundProfiles
import app.fieldtick.model.WatchConfig

/**
 * Per-detector captured background.
 *
 * @property cps mean background count rate.
 * @property microSvH mean background dose rate.
 * @property capturedAt wall-clock time of the capture, epoch ms.
 * @property cpsSigma 1σ uncertainty of [cps] (cps); null for backgrounds stored before it was recorded — then
 *   estimate it from [captureDurationS] (`√(cps / t)`) or treat the background as of unknown precision.
 * @property captureDurationS how long the background was accumulated, s; null when not recorded.
 */
data class DeviceBackground(
    val cps: Double,
    val microSvH: Double,
    val capturedAt: Long,
    val cpsSigma: Double? = null,
    val captureDurationS: Double? = null,
)

/** Remembered detector and per-device data. */
data class DeviceMemory(
    val lastDeviceAddress: String? = null,
    val lastDeviceName: String? = null,
    /** Reconnect automatically to [lastDeviceAddress] on app/service start. */
    val autoResume: Boolean = true,
    /**
     * Storage key → background (backgrounds differ ≈2.5× between RC-110 and RC-103, so they are per device). The
     * storage key is the bare serial for RadiaCode/simulator, `"$driverId:$serial"` for other drivers.
     */
    val backgrounds: Map<String, DeviceBackground> = emptyMap(),
    /**
     * Driver id of [lastDeviceAddress] (`"radiacode"`, `"scinticore"`, …); null = `"radiacode"` (values stored before
     * the driver layer). Only meaningful together with [lastDeviceAddress]: writing a blank address removes it.
     */
    val lastDeviceDriverId: String? = null,
) {
    /** [lastDeviceDriverId] with the pre-driver-layer default applied. */
    val lastDeviceDriverIdOrDefault: String get() = lastDeviceDriverId ?: DEFAULT_DRIVER
}

/**
 * Maps [AppSettings] ↔ DataStore [Preferences] with one key per field (`section.field`).
 *
 * Tolerance rules: missing key → data-class default; wrong type or unknown enum name → default;
 * unknown keys are ignored (and preserved, since writes only touch known keys); non-finite or
 * out-of-range numbers are clamped/replaced with defaults. Pure (JVM-testable).
 */
object SettingsCodec {
    // ---- Alarm
    private val aNotice = doublePreferencesKey("alarm.doseRateNotice")
    private val aWarning = doublePreferencesKey("alarm.doseRateWarning")
    private val aDanger = doublePreferencesKey("alarm.doseRateDanger")
    private val aRelEnabled = booleanPreferencesKey("alarm.relativeEnabled")
    private val aRelInteresting = doublePreferencesKey("alarm.relativeInteresting")
    private val aRelHot = doublePreferencesKey("alarm.relativeHot")
    private val aHotspotEnabled = booleanPreferencesKey("alarm.hotspotEnabled")
    private val aHotspotSigma = doublePreferencesKey("alarm.hotspotSigma")
    private val aDoseEnabled = booleanPreferencesKey("alarm.sessionDoseEnabled")
    private val aDose = doublePreferencesKey("alarm.sessionDoseMicroSv")
    private val aNoDataWarn = longPreferencesKey("alarm.noDataWarnMs")
    private val aNoDataAlarm = longPreferencesKey("alarm.noDataAlarmMs")
    private val aConnAlerts = booleanPreferencesKey("alarm.connectionAlertsEnabled")
    private val aConnWatch = booleanPreferencesKey("alarm.connectionAlertsOnWatch")
    private val aConnReAlert = longPreferencesKey("alarm.connectionReAlertMs")
    private val aAnnounceReconnect = booleanPreferencesKey("alarm.announceReconnect")
    private val aDetBattWarn = intPreferencesKey("alarm.detectorBatteryWarnPct")
    private val aDetBattCrit = intPreferencesKey("alarm.detectorBatteryCriticalPct")
    private val aPhoneBattWarn = intPreferencesKey("alarm.phoneBatteryWarnPct")
    private val aPhoneBattCrit = intPreferencesKey("alarm.phoneBatteryCriticalPct")
    private val aWriteDevice = booleanPreferencesKey("alarm.writeDeviceAlarms")
    private val aPeakAvailable = booleanPreferencesKey("alarm.peakLocatorAvailable")
    private val aPeakLocator = booleanPreferencesKey("alarm.peakLocatorEnabled")
    private val aPeakSpeak = booleanPreferencesKey("alarm.peakLocatorSpeak")

    // ---- Audio
    private val uSoundMode = stringPreferencesKey("audio.soundMode")
    private val uVolume = floatPreferencesKey("audio.volume")
    private val uAnnounce = booleanPreferencesKey("audio.announceEnabled")
    private val uAnnounceInterval = intPreferencesKey("audio.announceIntervalS")
    private val uAnnounceMinChange = intPreferencesKey("audio.announceMinChangePct")
    private val uAnnounceItems = stringSetPreferencesKey("audio.announceItems")
    private val uHeadset = booleanPreferencesKey("audio.headsetButtonAnnounces")
    private val uSpeaker = booleanPreferencesKey("audio.alarmsOnPhoneSpeaker")
    private val uTtsLang = stringPreferencesKey("audio.ttsLanguageTag")
    private val uSpeechRate = floatPreferencesKey("audio.speechRate")
    private val uSoundProfile = stringPreferencesKey("audio.soundProfile")
    private val uSoundProfiles = stringPreferencesKey("audio.soundProfiles")

    // ---- Display
    private val dHero = stringPreferencesKey("display.hero")
    private val dUnit = stringPreferencesKey("display.doseRateUnit")
    private val dSunlight = booleanPreferencesKey("display.sunlightMode")
    private val dGlove = booleanPreferencesKey("display.gloveMode")
    private val dKeepOn = booleanPreferencesKey("display.keepScreenOn")
    private val dDynamic = booleanPreferencesKey("display.dynamicColor")
    private val dAppearance = stringPreferencesKey("display.appearance")
    private val dPip = booleanPreferencesKey("display.pictureInPicture")
    private val dValueDisplay = stringPreferencesKey("display.valueDisplay")

    // ---- Watch / Map / Sharing
    private val wHaptic = booleanPreferencesKey("watch.hapticGeiger")
    private val wRelayHz = intPreferencesKey("watch.relayHz")
    private val wSpeaker = stringPreferencesKey("watch.speaker")
    private val wSpeakerAt = longPreferencesKey("watch.speakerChangedAtMs")
    private val mStyle = stringPreferencesKey("map.style")
    private val mCell = intPreferencesKey("map.heatCellMeters")
    private val mTrack = booleanPreferencesKey("map.recordTrack")
    private val mSpectra = booleanPreferencesKey("map.spectraAlongWalk")
    private val mSpectraS = intPreferencesKey("map.spectraIntervalS")
    private val sPrivate = booleanPreferencesKey("sharing.privateByDefault")
    private val sSharePrivateFindsMqtt = booleanPreferencesKey("sharing.sharePrivateFindsViaMqtt")
    private val sBlur = intPreferencesKey("sharing.blurMeters")
    private val sObserver = stringPreferencesKey("sharing.observerName")
    private val sTrimM = intPreferencesKey("sharing.trimStartEndMeters")
    private val sTrimMin = intPreferencesKey("sharing.trimStartEndMinutes")
    private val dlStart = stringPreferencesKey("doseLog.startDate")
    private val dlImported = booleanPreferencesKey("doseLog.includeImported")
    private val dlBackground = doublePreferencesKey("doseLog.backgroundMicroSvH")
    private val dlDay = doublePreferencesKey("doseLog.dayLevelMicroSv")
    private val dlMonth = doublePreferencesKey("doseLog.monthLevelMicroSv")
    private val dlYear = doublePreferencesKey("doseLog.yearLevelMicroSv")

    // ---- Device memory
    private val devAddress = stringPreferencesKey("device.lastAddress")
    private val devName = stringPreferencesKey("device.lastName")
    private val devAutoResume = booleanPreferencesKey("device.autoResume")
    private val devDriver = stringPreferencesKey("device.lastDriverId")
    private const val BG_PREFIX = "device.bg."

    fun readSettings(p: Preferences): AppSettings {
        val dA = AlarmConfig()
        val dU = AudioConfig()
        val dD = DisplayConfig()
        val dW = WatchConfig()
        val dM = MapConfig()
        val dS = SharingConfig()
        val dL = DoseLogConfig()
        return AppSettings(
            alarm = AlarmConfig(
                doseRateNotice = p.pos(aNotice, dA.doseRateNotice),
                doseRateWarning = p.pos(aWarning, dA.doseRateWarning),
                doseRateDanger = p.pos(aDanger, dA.doseRateDanger),
                relativeEnabled = p.get(aRelEnabled, dA.relativeEnabled),
                relativeInteresting = p.pos(aRelInteresting, dA.relativeInteresting),
                relativeHot = p.pos(aRelHot, dA.relativeHot),
                hotspotEnabled = p.get(aHotspotEnabled, dA.hotspotEnabled),
                hotspotSigma = p.pos(aHotspotSigma, dA.hotspotSigma),
                sessionDoseEnabled = p.get(aDoseEnabled, dA.sessionDoseEnabled),
                sessionDoseMicroSv = p.pos(aDose, dA.sessionDoseMicroSv),
                noDataWarnMs = p.get(aNoDataWarn, dA.noDataWarnMs).takeIf { it > 0 } ?: dA.noDataWarnMs,
                noDataAlarmMs = p.get(aNoDataAlarm, dA.noDataAlarmMs).takeIf { it > 0 } ?: dA.noDataAlarmMs,
                connectionAlertsEnabled = p.get(aConnAlerts, dA.connectionAlertsEnabled),
                connectionAlertsOnWatch = p.get(aConnWatch, dA.connectionAlertsOnWatch),
                connectionReAlertMs = p.get(aConnReAlert, dA.connectionReAlertMs).takeIf { it >= 0 } ?: dA.connectionReAlertMs,
                announceReconnect = p.get(aAnnounceReconnect, dA.announceReconnect),
                detectorBatteryWarnPct = p.get(aDetBattWarn, dA.detectorBatteryWarnPct).coerceIn(0, 100),
                detectorBatteryCriticalPct = p.get(aDetBattCrit, dA.detectorBatteryCriticalPct).coerceIn(0, 100),
                phoneBatteryWarnPct = p.get(aPhoneBattWarn, dA.phoneBatteryWarnPct).coerceIn(0, 100),
                phoneBatteryCriticalPct = p.get(aPhoneBattCrit, dA.phoneBatteryCriticalPct).coerceIn(0, 100),
                writeDeviceAlarms = p.get(aWriteDevice, dA.writeDeviceAlarms),
                peakLocatorAvailable = p.get(aPeakAvailable, dA.peakLocatorAvailable),
                peakLocatorEnabled = p.get(aPeakLocator, dA.peakLocatorEnabled),
                peakLocatorSpeak = p.get(aPeakSpeak, dA.peakLocatorSpeak),
            ),
            audio = AudioConfig(
                soundMode = p.enum(uSoundMode, dU.soundMode),
                volume = p.get(uVolume, dU.volume).let { if (it.isFinite()) it.coerceIn(0f, 1f) else dU.volume },
                announceEnabled = p.get(uAnnounce, dU.announceEnabled),
                announceIntervalS = p.get(uAnnounceInterval, dU.announceIntervalS).takeIf { it > 0 } ?: dU.announceIntervalS,
                announceMinChangePct = p.get(uAnnounceMinChange, dU.announceMinChangePct).coerceAtLeast(0),
                announceItems = p.safe(uAnnounceItems)?.let { names ->
                    names.mapNotNullTo(LinkedHashSet()) { n -> AnnounceItem.entries.firstOrNull { it.name == n } }
                } ?: dU.announceItems,
                headsetButtonAnnounces = p.get(uHeadset, dU.headsetButtonAnnounces),
                alarmsOnPhoneSpeaker = p.get(uSpeaker, dU.alarmsOnPhoneSpeaker),
                ttsLanguageTag = p.safe(uTtsLang)?.takeIf { it.isNotBlank() },
                speechRate = p.get(uSpeechRate, dU.speechRate).let { if (it.isFinite() && it > 0f) it.coerceIn(0.25f, 4f) else dU.speechRate },
                soundProfile = p.safe(uSoundProfile)?.takeIf { it in SoundProfileIds.builtIn } ?: dU.soundProfile,
                // Normalised on read, so a hand-edited or older value can never leave the picker without a profile.
                soundProfiles = SoundProfiles.encode(SoundProfiles.decode(p.safe(uSoundProfiles).orEmpty())),
            ),
            display = DisplayConfig(
                hero = p.enum(dHero, dD.hero),
                doseRateUnit = p.enum(dUnit, dD.doseRateUnit),
                sunlightMode = p.get(dSunlight, dD.sunlightMode),
                gloveMode = p.get(dGlove, dD.gloveMode),
                keepScreenOn = p.get(dKeepOn, dD.keepScreenOn),
                dynamicColor = p.get(dDynamic, dD.dynamicColor),
                appearance = p.enum(dAppearance, dD.appearance),
                pictureInPicture = p.get(dPip, dD.pictureInPicture),
                valueDisplay = p.enum(dValueDisplay, dD.valueDisplay),
            ),
            watch = WatchConfig(
                hapticGeiger = p.get(wHaptic, dW.hapticGeiger),
                relayHz = p.get(wRelayHz, dW.relayHz).coerceIn(1, 10),
                speaker = p.enum(wSpeaker, dW.speaker),
                speakerChangedAtMs = p.get(wSpeakerAt, dW.speakerChangedAtMs),
            ),
            map = MapConfig(
                style = p.enum(mStyle, dM.style),
                heatCellMeters = p.get(mCell, dM.heatCellMeters).coerceIn(1, 1_000),
                recordTrack = p.get(mTrack, dM.recordTrack),
                spectraAlongWalk = p.get(mSpectra, dM.spectraAlongWalk),
                spectraIntervalS = p.get(mSpectraS, dM.spectraIntervalS).coerceIn(MapConfig.MIN_SPECTRA_INTERVAL_S, MapConfig.MAX_SPECTRA_INTERVAL_S),
            ),
            sharing = SharingConfig(
                privateByDefault = p.get(sPrivate, dS.privateByDefault),
                sharePrivateFindsViaMqtt = p.get(sSharePrivateFindsMqtt, dS.sharePrivateFindsViaMqtt),
                blurMeters = p.get(sBlur, dS.blurMeters).coerceIn(0, 100_000),
                observerName = p.get(sObserver, dS.observerName),
                trimStartEndMeters = p.get(sTrimM, dS.trimStartEndMeters).coerceIn(0, 10_000),
                trimStartEndMinutes = p.get(sTrimMin, dS.trimStartEndMinutes).coerceIn(0, 120),
            ),
            doseLog = DoseLogConfig(
                startDate = p.get(dlStart, dL.startDate),
                includeImported = p.get(dlImported, dL.includeImported),
                backgroundMicroSvH = p.get(dlBackground, dL.backgroundMicroSvH).takeIf { it.isFinite() && it > 0.0 } ?: dL.backgroundMicroSvH,
                dayLevelMicroSv = p.get(dlDay, dL.dayLevelMicroSv).let { if (it.isFinite() && it > 0.0) it else 0.0 },
                monthLevelMicroSv = p.get(dlMonth, dL.monthLevelMicroSv).let { if (it.isFinite() && it > 0.0) it else 0.0 },
                yearLevelMicroSv = p.get(dlYear, dL.yearLevelMicroSv).let { if (it.isFinite() && it > 0.0) it else 0.0 },
            ),
        )
    }

    /** Writes every known field of [s] into [p]; other keys are left untouched. */
    fun writeSettings(p: MutablePreferences, s: AppSettings) {
        with(s.alarm) {
            p[aNotice] = doseRateNotice; p[aWarning] = doseRateWarning; p[aDanger] = doseRateDanger
            p[aRelEnabled] = relativeEnabled; p[aRelInteresting] = relativeInteresting; p[aRelHot] = relativeHot
            p[aHotspotEnabled] = hotspotEnabled; p[aHotspotSigma] = hotspotSigma
            p[aDoseEnabled] = sessionDoseEnabled; p[aDose] = sessionDoseMicroSv
            p[aNoDataWarn] = noDataWarnMs; p[aNoDataAlarm] = noDataAlarmMs
            p[aConnAlerts] = connectionAlertsEnabled; p[aConnWatch] = connectionAlertsOnWatch; p[aConnReAlert] = connectionReAlertMs; p[aAnnounceReconnect] = announceReconnect
            p[aDetBattWarn] = detectorBatteryWarnPct; p[aDetBattCrit] = detectorBatteryCriticalPct
            p[aPhoneBattWarn] = phoneBatteryWarnPct; p[aPhoneBattCrit] = phoneBatteryCriticalPct
            p[aWriteDevice] = writeDeviceAlarms
            p[aPeakAvailable] = peakLocatorAvailable
            p[aPeakLocator] = peakLocatorEnabled
            p[aPeakSpeak] = peakLocatorSpeak
        }
        with(s.audio) {
            p[uSoundMode] = soundMode.name; p[uVolume] = volume; p[uAnnounce] = announceEnabled
            p[uAnnounceInterval] = announceIntervalS; p[uAnnounceMinChange] = announceMinChangePct
            p[uAnnounceItems] = announceItems.mapTo(LinkedHashSet()) { it.name }
            p[uHeadset] = headsetButtonAnnounces; p[uSpeaker] = alarmsOnPhoneSpeaker
            if (ttsLanguageTag.isNullOrBlank()) p.remove(uTtsLang) else p[uTtsLang] = ttsLanguageTag!!
            p[uSpeechRate] = speechRate
            p[uSoundProfile] = soundProfile; p[uSoundProfiles] = soundProfiles
        }
        with(s.display) {
            p[dHero] = hero.name; p[dUnit] = doseRateUnit.name; p[dSunlight] = sunlightMode
            p[dGlove] = gloveMode; p[dKeepOn] = keepScreenOn; p[dDynamic] = dynamicColor
            p[dAppearance] = appearance.name; p[dPip] = pictureInPicture
            p[dValueDisplay] = valueDisplay.name
        }
        p[wHaptic] = s.watch.hapticGeiger; p[wRelayHz] = s.watch.relayHz
        p[wSpeaker] = s.watch.speaker.name; p[wSpeakerAt] = s.watch.speakerChangedAtMs
        p[mStyle] = s.map.style.name; p[mCell] = s.map.heatCellMeters; p[mTrack] = s.map.recordTrack
        p[mSpectra] = s.map.spectraAlongWalk; p[mSpectraS] = s.map.spectraIntervalS
        p[sPrivate] = s.sharing.privateByDefault
        p[sSharePrivateFindsMqtt] = s.sharing.sharePrivateFindsViaMqtt
        p[sBlur] = s.sharing.blurMeters; p[sObserver] = s.sharing.observerName
        p[sTrimM] = s.sharing.trimStartEndMeters; p[sTrimMin] = s.sharing.trimStartEndMinutes
        with(s.doseLog) {
            p[dlStart] = startDate; p[dlImported] = includeImported
            p[dlBackground] = backgroundMicroSvH
            p[dlDay] = dayLevelMicroSv; p[dlMonth] = monthLevelMicroSv; p[dlYear] = yearLevelMicroSv
        }
    }

    fun readDevice(p: Preferences): DeviceMemory {
        val bg = HashMap<String, DeviceBackground>()
        // Background entries: device.bg.<serial> = "cps;microSvH;capturedAt[;cpsSigma;captureDurationS]"
        // (Locale-independent; see encodeBackground).
        for ((key, value) in p.asMap()) {
            if (!key.name.startsWith(BG_PREFIX) || value !is String) continue
            val serial = key.name.removePrefix(BG_PREFIX)
            decodeBackground(value)?.let { bg[serial] = it }
        }
        return DeviceMemory(
            lastDeviceAddress = p.safe(devAddress)?.takeIf { it.isNotBlank() },
            lastDeviceName = p.safe(devName)?.takeIf { it.isNotBlank() },
            autoResume = p.get(devAutoResume, true),
            backgrounds = bg,
            lastDeviceDriverId = p.safe(devDriver)?.takeIf { it.isNotBlank() },
        )
    }

    fun writeDevice(p: MutablePreferences, d: DeviceMemory) {
        if (d.lastDeviceAddress.isNullOrBlank()) p.remove(devAddress) else p[devAddress] = d.lastDeviceAddress
        if (d.lastDeviceName.isNullOrBlank()) p.remove(devName) else p[devName] = d.lastDeviceName
        // A driver id without an address is meaningless: forgetting the device (blank address) also forgets it.
        if (d.lastDeviceAddress.isNullOrBlank() || d.lastDeviceDriverId.isNullOrBlank()) p.remove(devDriver) else p[devDriver] = d.lastDeviceDriverId
        p[devAutoResume] = d.autoResume
        // Drop the entries this version reads (so a forgotten device disappears), but keep ones whose format it can't
        // decode: they were written by a newer version and must survive a downgrade/upgrade round trip.
        p.asMap().filter { (k, v) -> k.name.startsWith(BG_PREFIX) && (v !is String || decodeBackground(v) != null) }
            .keys.forEach { p.remove(it) }
        for ((serial, b) in d.backgrounds) {
            if (serial.isNotBlank()) p[stringPreferencesKey(BG_PREFIX + serial)] = encodeBackground(b)
        }
    }

    /**
     * `cps;microSvH;capturedAt;cpsSigma;captureDurationS` — unknown optional fields are empty. Older app
     * versions wrote only the first three fields; [decodeBackground] accepts both (and ignores extra trailing
     * fields a newer version might add).
     */
    internal fun encodeBackground(b: DeviceBackground): String {
        fun opt(d: Double?) = d?.takeIf { it.isFinite() && it >= 0 }?.toString() ?: ""
        return "${b.cps};${b.microSvH};${b.capturedAt};${opt(b.cpsSigma)};${opt(b.captureDurationS)}"
    }

    internal fun decodeBackground(v: String): DeviceBackground? {
        val parts = v.split(';')
        if (parts.size < 3) return null
        val cps = parts[0].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val usv = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val at = parts[2].toLongOrNull() ?: return null
        // Optional fields: malformed → unknown, never a reason to drop the whole background.
        fun opt(i: Int) = parts.getOrNull(i)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
        return DeviceBackground(cps, usv, at, cpsSigma = opt(3), captureDurationS = opt(4))
    }

    // ---- tolerant getters: a key stored with a different type (e.g. after a downgrade) reads as missing.
    // Preferences.Key equality is by name, so look the raw value up and type-check it explicitly.

    private inline fun <reified T : Any> Preferences.safe(key: Preferences.Key<T>): T? = asMap()[key] as? T

    private inline fun <reified T : Any> Preferences.get(key: Preferences.Key<T>, default: T): T = safe(key) ?: default

    private fun Preferences.pos(key: Preferences.Key<Double>, default: Double): Double =
        safe(key)?.takeIf { it.isFinite() && it > 0 } ?: default

    private inline fun <reified E : Enum<E>> Preferences.enum(key: Preferences.Key<String>, default: E): E {
        val name = safe(key) ?: return default
        return enumValues<E>().firstOrNull { it.name == name } ?: default
    }
}
