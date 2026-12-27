@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.AboutActions
import app.fieldtick.settings.AboutUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group

@Composable
fun AboutScreen(state: AboutUiState, actions: AboutActions, modifier: Modifier = Modifier) {
    var showLicenceTexts by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    val libraries = rememberLibraryNotices()
    if (showPrivacy) PrivacyPolicyDialog(onOpenUrl = actions::onOpenUrl, onDismiss = { showPrivacy = false })
    if (showLicenceTexts) LicenceTextsDialog(onDismiss = { showLicenceTexts = false })
    SettingsScaffold(title = stringResource(R.string.about_title), onBack = actions::onBack, modifier = modifier) {
        block("hero", topPadding = false) {
            val cs = MaterialTheme.colorScheme
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = MaterialShapes.Cookie12Sided.toShape(), color = cs.primary, contentColor = cs.onPrimary, modifier = Modifier.size(64.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Sensors, null, Modifier.size(32.dp)) }
                    }
                    Spacer(Modifier.size(16.dp))
                    Column {
                        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineSmall)
                        Text(
                            stringResource(R.string.about_version, state.versionName.ifBlank { "?" }, state.versionCode) +
                                (if (state.buildType.isNotBlank()) " · " + state.buildType else ""),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.gitSha?.let { Text(it.take(10), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        block("tagline") {
            Text(
                stringResource(R.string.about_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        group("safety") {
            row {
                NavRow(
                    it, stringResource(R.string.safety_title), onClick = actions::onOpenSafety,
                    summary = stringResource(R.string.about_safety_summary), leading = { RowIcon(Icons.Outlined.HealthAndSafety) },
                )
            }
        }
        group("privacy") {
            row {
                NavRow(
                    it, stringResource(R.string.about_privacy_title), onClick = { showPrivacy = true },
                    summary = stringResource(R.string.about_privacy_summary), leading = { RowIcon(Icons.Outlined.PrivacyTip) },
                )
            }
        }
        feedbackGroup("feedback", actions::onOpenFeedback)
        group("licenses", header = { stringResource(R.string.about_licenses_header) }, footer = { stringResource(R.string.about_licenses_footer) }) {
            row {
                NavRow(
                    it, stringResource(R.string.about_texts_title), onClick = { showLicenceTexts = true },
                    summary = stringResource(R.string.about_texts_summary), leading = { RowIcon(Icons.Outlined.Description) },
                )
            }
            CuratedNotices.forEach { n ->
                row {
                    NavRow(
                        it, n.name, onClick = { actions.onOpenUrl(n.url) },
                        summary = stringResource(n.usage) + "\n" + n.holder + " · " + (n.license ?: stringResource(n.licenseRes)),
                        trailing = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = stringResource(R.string.about_open_link)) },
                        showChevron = false,
                    )
                }
            }
            libraries.forEach { lib ->
                row {
                    NavRow(
                        it, lib.name, onClick = { actions.onOpenUrl(lib.url) },
                        summary = (if (lib.count > 1) pluralStringResource(R.plurals.about_libraries_count, lib.count, lib.count) else lib.detail) +
                            "\n" + lib.licence,
                        trailing = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = stringResource(R.string.about_open_link)) },
                        showChevron = false,
                    )
                }
            }
        }
        block("affiliation") {
            Text(
                stringResource(R.string.about_affiliation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}
