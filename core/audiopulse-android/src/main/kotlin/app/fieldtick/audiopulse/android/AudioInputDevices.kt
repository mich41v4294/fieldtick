package app.fieldtick.audiopulse.android

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.TickOutputRoute
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Kinds of audio input that make sense for pulse counting. */
enum class InputKind(val key: String) {
    BUILT_IN_MIC("builtin-mic"),
    /** USB-C audio adapter or headset with a microphone input (the usual way on jack-less phones). */
    USB_HEADSET("usb-headset"),
    /** Other USB audio class device (audio interface, sound card): line inputs, often higher rates. */
    USB_DEVICE("usb-device"),
    /** 3.5 mm jack headset microphone. */
    WIRED_HEADSET("wired-headset"),
    LINE("line"),
}

/**
 * One selectable input, platform-free so the setup UI can show it.
 *
 * @property sampleRates rates the device reports; empty = "any" (Android's convention).
 */
data class AudioInputInfo(
    val id: Int,
    val kind: InputKind,
    val name: String,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
    /** Stable identity across AudioDeviceInfo id changes when an adapter is replugged. */
    val deviceKey: String = kind.key,
)

/**
 * Chooses a capture rate. Pulse counting needs only 48 kHz (every Android device must capture
 * 44.1/48 kHz, CDD 5.4.1); pulse-height analysis benefits from more samples per pulse
 * (≈ 5 at 48 kHz, 19 at 192 kHz for a 100 µs pulse), so it asks for the highest the device lists.
 * Note: a device may accept a high rate and resample from 48 kHz internally, which adds samples but
 * no bandwidth; the diagnostics show requested vs actual rate (check on device, AUDIO_INPUT.md).
 */
object SampleRatePlanner {
    val COUNTING = listOf(48_000, 44_100)
    val SPECTRUM = listOf(192_000, 176_400, 96_000, 88_200, 48_000, 44_100)

    fun candidates(mode: InputMode, deviceRates: List<Int>): List<Int> {
        val wanted = if (mode == InputMode.PULSE_HEIGHT_SPECTRUM) SPECTRUM else COUNTING
        if (deviceRates.isEmpty()) return wanted
        val supported = wanted.filter { it in deviceRates }
        return supported.ifEmpty { listOf(deviceRates.max()) }
    }
}

/**
 * Lists the usable inputs and watches them come and go (USB-C adapters are plugged and pulled in
 * the field). Bluetooth headset microphones (SCO) are excluded: 8–16 kHz with heavy voice processing.
 */
class AudioInputDevices(context: Context) {
    private val am = context.applicationContext.getSystemService(AudioManager::class.java)

    fun list(): List<AudioInputInfo> = am.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { it.toInfo() }

    fun device(id: Int): AudioDeviceInfo? = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }

    /**
     * Finds a previously selected input without confusing it with another adapter that reused the
     * numeric [id]. Legacy targets store only [InputKind.key], so those retain the old id lookup.
     */
    fun device(id: Int, stableKey: String?): AudioDeviceInfo? {
        val devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val byId = devices.firstOrNull { it.id == id }
        if (byId != null && (stableKey == null || stableKey == stableDeviceKey(byId) || stableKey == kindOf(byId.type)?.key)) {
            return byId
        }
        return stableKey?.let { key -> devices.firstOrNull { stableDeviceKey(it) == key } }
    }

    /** True if the device implements `MediaRecorder.AudioSource.UNPROCESSED` (CDD 5.11). */
    val unprocessedSupported: Boolean
        get() = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)?.toBoolean() == true

    /** The current input list, re-emitted on every plug/unplug. */
    fun changes(): Flow<List<AudioInputInfo>> = callbackFlow {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { trySend(list()) }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { trySend(list()) }
        }
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
        trySend(list())
        awaitClose { am.unregisterAudioDeviceCallback(cb) }
    }

    /**
     * Where FieldTick's ticks (media usage) play right now, for [app.fieldtick.audiopulse.FeedbackRules].
     * A USB or wired headset shares the adapter with the input: crosstalk is possible.
     */
    fun tickRoute(): TickOutputRoute {
        val outs: List<AudioDeviceInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).mapNotNull { d ->
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == d.type && it.address == d.address }
            }
        } else {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        return routeOf(outs.map { it.type })
    }

    companion object {
        fun kindOf(type: Int): InputKind? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> InputKind.BUILT_IN_MIC
            AudioDeviceInfo.TYPE_USB_HEADSET -> InputKind.USB_HEADSET
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> InputKind.USB_DEVICE
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> InputKind.WIRED_HEADSET
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> InputKind.LINE
            else -> null // Bluetooth SCO, telephony, FM tuner, remote submix …
        }

        /**
         * Stable, non-personal identity for an input adapter. Android's numeric [AudioDeviceInfo.id]
         * is only valid for the current enumeration; USB address/type (with product name as a
         * fallback) survives unplug/replug and keeps saved audio targets and storage keys unique.
         */
        fun stableDeviceKey(device: AudioDeviceInfo): String {
            val kind = kindOf(device.type) ?: return "audio-type-${device.type}"
            if (kind == InputKind.BUILT_IN_MIC) return kind.key
            val address = runCatching { device.address }.getOrNull().orEmpty().trim()
            val product = runCatching { device.productName?.toString() }.getOrNull().orEmpty().trim()
            val identity = address.ifBlank { product.ifBlank { "id-${device.id}" } }
            return listOf(kind.key, device.type.toString(), identity)
                .joinToString(":") { it.replace(Regex("[^A-Za-z0-9._-]+"), "-") }
        }

        /** Decides the tick route from the media output device types, most specific first. */
        @android.annotation.SuppressLint("InlinedApi") // plain int comparisons; newer types never occur on older devices
        fun routeOf(outputTypes: List<Int>): TickOutputRoute {
            val other = setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_HDMI,
            )
            val sameAdapter = setOf(
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_LINE_ANALOG,
            )
            return when {
                outputTypes.any { it in other } -> TickOutputRoute.OTHER_DEVICE
                outputTypes.any { it in sameAdapter } -> TickOutputRoute.WIRED_SAME_ADAPTER
                outputTypes.isEmpty() -> TickOutputRoute.NONE
                else -> TickOutputRoute.PHONE_SPEAKER
            }
        }

        private fun AudioDeviceInfo.toInfo(): AudioInputInfo? {
            if (!isSource) return null
            val kind = kindOf(type) ?: return null
            val label = productName?.toString()?.takeIf { it.isNotBlank() && kind != InputKind.BUILT_IN_MIC } ?: kind.key
            return AudioInputInfo(
                id = id,
                kind = kind,
                name = label,
                sampleRates = sampleRates.toList(),
                channelCounts = channelCounts.toList(),
                deviceKey = stableDeviceKey(this),
            )
        }
    }
}
