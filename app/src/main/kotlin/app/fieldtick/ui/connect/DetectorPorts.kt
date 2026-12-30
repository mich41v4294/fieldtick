package app.fieldtick.ui.connect

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.companion.DetectorCompanion
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Detector display settings last written from the app (the detector has no read command for them). */
data class DisplayMemory(val brightness: Int? = null, val autoOffS: Int? = null)

/** The remembered detector and per-detector UI memory. Every call does its own IO off the main thread. */
interface DetectorMemory {
    suspend fun savedTarget(): Target?

    /** Forgets the remembered detector (app prefs + the settings' device memory) and turns auto-resume off. */
    suspend fun forget()

    /** Drops the simulator as the remembered target. */
    suspend fun clearSimulator()

    suspend fun display(serial: String): DisplayMemory
    suspend fun saveDisplay(serial: String, memory: DisplayMemory)
}

/** CompanionDeviceManager association of the detector. */
interface CompanionPort {
    val supported: Boolean
    suspend fun isAssociated(address: String): Boolean
    suspend fun disassociate(address: String)
}

class AppDetectorMemory(private val app: FieldTickApp) : DetectorMemory {
    private val displayPrefs get() = SharedPreferencesKeyValueStore.open(app, PrefsFiles.DEVICE_DISPLAY)

    override suspend fun savedTarget(): Target? = withContext(Dispatchers.IO) { app.savedTarget() }

    override suspend fun forget() = withContext(Dispatchers.IO) {
        app.forgetTarget()
        runCatchingCancellable { app.graph.knownDetectors.forget() }
        try {
            app.graph.dataAsync().settings.updateDevice { it.copy(lastDeviceAddress = null, lastDeviceName = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.graph.session.log("forget detector: settings update failed: ${e.message}")
        }
        Unit
    }

    override suspend fun clearSimulator() = withContext(Dispatchers.IO) { app.clearSimulatorTarget() }

    override suspend fun display(serial: String): DisplayMemory = withContext(Dispatchers.IO) {
        val p = displayPrefs
        DisplayMemory(
            brightness = p.getInt("brt:$serial", -1).takeIf { it >= 0 },
            autoOffS = p.getInt("off:$serial", -1).takeIf { it > 0 },
        )
    }

    override suspend fun saveDisplay(serial: String, memory: DisplayMemory) = withContext(Dispatchers.IO) {
        displayPrefs.edit(commit = true) {
            memory.brightness?.let { putInt("brt:$serial", it) }
            memory.autoOffS?.let { putInt("off:$serial", it) }
        }
        Unit
    }
}

class AppCompanionPort(private val context: Context) : CompanionPort {
    override val supported: Boolean by lazy { runCatching { DetectorCompanion.isSupported(context) }.getOrDefault(false) }

    override suspend fun isAssociated(address: String): Boolean =
        withContext(Dispatchers.IO) { runCatching { DetectorCompanion.isAssociated(context, address) }.getOrDefault(false) }

    override suspend fun disassociate(address: String) = withContext(Dispatchers.IO) { DetectorCompanion.disassociate(context, address) }
}

/** Localised text for a scan failure. */
fun scanErrorText(text: TextResolver, e: Throwable): String {
    val msg = e.message.orEmpty()
    return when {
        msg.contains("Bluetooth is off", ignoreCase = true) -> text.get(R.string.ft_setup_gate_bt_off)
        msg.isNotBlank() -> text.get(R.string.ft_setup_scan_failed, msg)
        else -> text.get(R.string.ft_setup_scan_failed, e.javaClass.simpleName)
    }
}
