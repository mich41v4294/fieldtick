package app.fieldtick.ui.diagnostics

import android.net.Uri
import app.fieldtick.crash.CrashReportsAccess
import app.fieldtick.crash.WatchCrashFetch
import app.fieldtick.crash.WatchCrashFormat
import app.fieldtick.engine.SurveyState

/** Builds the redacted bug-report ZIP (shared by Diagnostics and the post-crash prompt). */
internal object BugReport {
    suspend fun write(s: SurveyState, p: app.fieldtick.prefs.UiPrefs, files: DiagnosticsFiles, crash: CrashReportsAccess): Uri {
        val r = files.redactor()
        val settingsJson = runCatching { r.settings(files.settingsSnapshot()) }.getOrElse { "{\"error\":\"settings unavailable\"}" }
        // Ask the watch for its crash records (about 3 s at most); no watch, or an old watch app: report it and go on.
        val watch = runCatching { crash.watchCrashes() }.getOrDefault(WatchCrashFetch.Unreachable)
        val texts = linkedMapOf(
            "README.txt" to "FieldTick bug report\n\n" + r.text(files.appInfo()) + "\n" + DiagnosticsViewModel.PRIVACY_NOTE +
                WatchCrashFormat.readmeLine(watch),
            "log.txt" to r.text(s.log.joinToString("\n")),
            "state.txt" to DiagnosticsLogic.stateDump(s, r),
            "device.txt" to r.text(deviceText(s, r)),
            "settings.json" to settingsJson,
            "ui_prefs.txt" to r.text(p.toString()),
        )
        val crashes = runCatching { crash.combinedText() }.getOrDefault("")
        if (crashes.isNotBlank()) texts["crashes.txt"] = r.text(crashes)
        if (watch is WatchCrashFetch.Reply) texts["watch-crashes.txt"] = r.text(WatchCrashFormat.text(watch.report))
        // Runs `logcat`: never on the main thread (the export is launched from the UI).
        val bt = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { files.bluetoothLog() }.getOrDefault("") }
        if (bt.isNotBlank()) texts["bluetooth-app-log.txt"] = BluetoothAppLog.HEADER + r.text(bt)
        return files.writeBundle(texts)
    }

    private fun deviceText(s: SurveyState, r: DebugRedactor): String = buildString {
        appendLine("target=${DiagnosticsLogic.target(s.target, r)}")
        val d = s.device
        if (d == null) {
            appendLine("no detector info")
        } else {
            appendLine("driver=${d.driverId} vendor=${d.vendor} simulated=${d.simulated} doseRateDerived=${d.doseRateDerived}")
            appendLine("model=${d.model} serial=${r.serial(d.serial)} firmware=${d.firmware} (${d.firmwareBuild})")
            appendLine("capabilities=${d.capabilities?.supported?.sorted()?.joinToString(",")}")
            appendLine("cpsPerMicroSvH=${d.cpsPerMicroSvH} configSource=${d.configSource}")
            appendLine("battery=${d.batteryPct} charging=${d.charging} temperatureC=${d.temperatureC} deviceDoseMicroSv=${d.deviceDoseMicroSv}")
            appendLine("incompleteBuffers=${d.incompleteBuffers}")
            appendLine("recordCounts=${d.recordCounts}")
            val r = d.alarmRegisters
            if (r == null) {
                appendLine("registers: not read")
            } else {
                val a = r.settings
                appendLine("soundSources=${a?.soundSources} vibrationSources=${a?.vibrationSources}")
                appendLine("soundOn=${a?.soundOn} vibrationOn=${a?.vibrationOn}")
                appendLine("doseRateLevels=${a?.doseRateLevelsMicroSvH} µSv/h")
                appendLine("backupAlarmsWritten=${r.backupAlarmsWritten} error=${r.error}")
            }
        }
        appendLine("link=${s.link.copy(lastError = s.link.lastError?.let(r::text))}")
    }
}
