package app.fieldtick.feedback

import android.content.Context
import android.os.Build
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueFacts

/**
 * The non-personal facts that prefill a GitHub issue form: app version and build flavour, Android version, phone
 * make and model, and (when a detector is connected) its model, firmware and transport. Never the detector serial,
 * a Bluetooth address, a position or a name; [GitHubIssues] sanitises every value again.
 */
fun issueFacts(context: Context, survey: SurveyState? = null, summary: String = "", zipAttached: Boolean? = null): IssueFacts {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    val device = survey?.device
    val phone = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ")
    return IssueFacts(
        appVersion = version,
        flavour = BUILD_FLAVOUR,
        androidVersion = Build.VERSION.RELEASE.orEmpty(),
        phone = phone,
        detectorModel = device?.model.orEmpty(),
        detectorFirmware = device?.firmware.orEmpty(),
        transportOption = GitHubIssues.transportOption(survey?.link?.transport),
        summary = summary,
        zipAttached = zipAttached,
    )
}
