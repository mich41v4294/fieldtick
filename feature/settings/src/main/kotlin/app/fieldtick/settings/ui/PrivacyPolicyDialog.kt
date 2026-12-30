package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.settings.R
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Asset folder the app build fills with PRIVACY.md / PRIVACY.cs.md / PRIVACY.sk.md (see app/build.gradle.kts). */
private const val PRIVACY_ASSET_DIR = "privacy"

internal enum class PrivacyBlockKind { TITLE, HEADING, BODY }

internal data class PrivacyBlock(val kind: PrivacyBlockKind, val text: String)

/** Asset file for [language] (cs/sk have their own; everything else reads the English text). */
internal fun privacyAssetName(language: String): String = when (language) {
    "cs" -> "PRIVACY.cs.md"
    "sk" -> "PRIVACY.sk.md"
    else -> "PRIVACY.md"
}

/** Turns the policy's small Markdown subset (headings, bullets, one table, bold/italic, links) into plain blocks. */
internal fun parsePrivacyMarkdown(markdown: String): List<PrivacyBlock> {
    fun plain(s: String): String = s
        .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        .replace("**", "")
        .replace(Regex("(?<![\\w*])\\*([^*]+)\\*(?![\\w*])"), "$1")
        .trim()
    val out = mutableListOf<PrivacyBlock>()
    markdown.lines().forEach { raw ->
        val line = raw.trim()
        when {
            line.isEmpty() -> Unit
            line.startsWith("# ") -> out += PrivacyBlock(PrivacyBlockKind.TITLE, plain(line.removePrefix("# ")))
            line.startsWith("## ") -> out += PrivacyBlock(PrivacyBlockKind.HEADING, plain(line.removePrefix("## ")))
            line.startsWith("|") -> {
                val cells = line.trim('|').split('|').map { it.trim() }
                if (cells.any { it.isNotEmpty() && !it.all { c -> c == '-' } } && cells.first() != "Kdy" && cells.first() != "When" && cells.first() != "Kedy") {
                    out += PrivacyBlock(PrivacyBlockKind.BODY, cells.joinToString("\n") { plain(it) })
                }
            }
            line.startsWith("- ") -> out += PrivacyBlock(PrivacyBlockKind.BODY, "• " + plain(line.removePrefix("- ")))
            else -> out += PrivacyBlock(PrivacyBlockKind.BODY, plain(line))
        }
    }
    return out
}

/**
 * The privacy policy, offline: the app build bundles PRIVACY.md (per language) into the APK assets. The public
 * URL ([R.string.privacy_policy_url], one constant in privacy_url.xml) is offered as the secondary action.
 */
@Composable
internal fun PrivacyPolicyDialog(onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val language = LocalConfiguration.current.locales[0].language
    val blocks = remember(assets, language) {
        val name = privacyAssetName(language)
        val text = runCatching { assets.open("$PRIVACY_ASSET_DIR/$name").bufferedReader().use { it.readText() } }.getOrNull()
        text?.let(::parsePrivacyMarkdown).orEmpty()
    }
    val url = stringResource(R.string.privacy_policy_url)
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.about_privacy_title)) },
        text = {
            if (blocks.isEmpty()) {
                Text(stringResource(R.string.about_privacy_missing))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(blocks) { b ->
                        Text(
                            b.text,
                            style = when (b.kind) {
                                PrivacyBlockKind.TITLE -> MaterialTheme.typography.titleMedium
                                PrivacyBlockKind.HEADING -> MaterialTheme.typography.titleSmall
                                PrivacyBlockKind.BODY -> MaterialTheme.typography.bodyMedium
                            },
                            fontWeight = if (b.kind == PrivacyBlockKind.BODY) null else FontWeight.SemiBold,
                            modifier = Modifier.padding(top = if (b.kind == PrivacyBlockKind.BODY) 2.dp else 10.dp, bottom = 2.dp),
                        )
                    }
                }
            }
        },
        dismissButton = { FtDialogDismissButton(onClick = { onOpenUrl(url) }) { Text(stringResource(R.string.about_privacy_open_online)) } },
        confirmButton = { FtDialogConfirmButton(onClick = onDismiss) { Text(stringResource(R.string.about_texts_close)) } },
    )
}
