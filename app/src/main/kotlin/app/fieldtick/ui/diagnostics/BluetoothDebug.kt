package app.fieldtick.ui.diagnostics

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.fieldtick.R
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.engine.LinkInfo
import app.fieldtick.model.TransportKind
import java.util.concurrent.TimeUnit

/**
 * When to offer the Bluetooth debugging guide. Android's own Bluetooth logs (the HCI snoop log, pairing, the
 * controller) can't be read by an app; the guide tells the user how to turn them on in Developer options and how to
 * hand them over in a system bug report. FieldTick's bug-report ZIP itself adds the Bluetooth lines Android logs inside
 * FieldTick's own process ([BluetoothAppLog]).
 */
object BluetoothDebugPrompt {
    /** Live hint: the Bluetooth LE link dropped at least this often in the running survey. */
    const val LIVE_RECONNECTS = 3

    /** Before a bug report is exported: a Bluetooth LE detector whose link dropped (or is paired although it shouldn't be). */
    fun offerBeforeExport(link: LinkInfo): Boolean =
        link.transport == TransportKind.BLE && (link.reconnects > 0 || link.unneededPairing)

    /** On the Live tab: repeated drops of a Bluetooth LE link (the unneeded-pairing case has its own, more precise card). */
    fun hintOnLive(running: Boolean, link: LinkInfo, dismissed: Boolean): Boolean =
        running && !dismissed && link.transport == TransportKind.BLE && link.reconnects >= LIVE_RECONNECTS && !link.unneededPairing

    private const val KEY_DISMISSED = "bt_debug_card_dismissed"

    fun dismissed(context: Context): Boolean = SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).getBoolean(KEY_DISMISSED, false)

    fun dismiss(context: Context) {
        SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).edit { putBoolean(KEY_DISMISSED, true) }
    }

    /** Developer options (where "Enable Bluetooth HCI snoop log" and "Take bug report" live); Settings as fallback. */
    fun openDeveloperOptions(context: Context) {
        val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(dev) }.isFailure) {
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

/**
 * The guide: why system Bluetooth logs help, how to turn on the HCI snoop log, reproduce the problem, take a system
 * bug report and share it together with FieldTick's own report. [onContinue] (export flow) adds "Export without".
 */
@Composable
fun BluetoothDebugDialog(onDismiss: () -> Unit, onContinue: (() -> Unit)? = null) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.BluetoothSearching, contentDescription = null) },
        title = { Text(stringResource(R.string.ft_bt_debug_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.ft_bt_debug_body))
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { BluetoothDebugPrompt.openDeveloperOptions(context); onDismiss() }) {
                Text(stringResource(R.string.ft_bt_debug_open_developer))
            }
        },
        dismissButton = {
            FtDialogDismissButton(onClick = onContinue ?: onDismiss) {
                Text(stringResource(if (onContinue != null) R.string.ft_bt_debug_export_now else R.string.ft_bt_debug_close))
            }
        },
    )
}

/**
 * The Bluetooth lines Android logs inside FieldTick's own process (`BluetoothGatt` connection states with their
 * status codes, connection-parameter updates, MTU, notification setup, scanning) plus FieldTick's log tag. An app may
 * only read its own process's log; the system Bluetooth stack's log needs a system bug report (see [BluetoothDebugDialog]).
 */
internal object BluetoothAppLog {
    val TAGS = listOf("BluetoothGatt", "BluetoothAdapter", "BluetoothDevice", "BluetoothLeScanner", "BluetoothManager", "FieldTick")

    /** Bytes kept from the end of the log. */
    const val MAX_BYTES = 512 * 1024

    fun command(pid: Int, lines: Int = 5000): List<String> =
        listOf("logcat", "-d", "-v", "threadtime", "--pid=$pid", "-t", lines.toString()) + TAGS.map { "$it:V" } + "*:S"

    /** Blocking (call off the main thread). `logcat` writes to a temporary file and is killed after [TIMEOUT_S]. */
    fun read(): String = runCatching {
        val out = java.io.File.createTempFile("bt-app-log", ".txt")
        try {
            val p = ProcessBuilder(command(android.os.Process.myPid())).redirectErrorStream(true).redirectOutput(out).start()
            if (!p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) p.destroyForcibly()
            val text = out.readText()
            if (text.length > MAX_BYTES) text.takeLast(MAX_BYTES) else text
        } finally {
            out.delete()
        }
    }.getOrDefault("")

    const val TIMEOUT_S = 5L

    const val HEADER =
        "# Bluetooth lines Android logged inside FieldTick's process (connection states and status codes, connection\n" +
            "# parameters, MTU, notifications). The system Bluetooth stack's own log (HCI snoop log, pairing, controller)\n" +
            "# is not readable by apps: enable \"Bluetooth HCI snoop log\" in Developer options, reproduce the problem and\n" +
            "# attach a system bug report (Developer options > Take bug report). Addresses and serials are replaced by codes.\n"
}
