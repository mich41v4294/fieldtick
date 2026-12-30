@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.ftSegmentedShapes
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.ui.permissions.text

/** What the explainer lists, in order; `optional` features get an "Optional" tag. */
internal val ExplainerFeatures: List<Pair<JitFeature, Boolean>> = listOf(
    JitFeature.BLUETOOTH to false,
    JitFeature.LOCATION to false,
    JitFeature.NOTIFICATIONS to false,
    JitFeature.NEARBY to true,
    JitFeature.MICROPHONE to true,
    JitFeature.CAMERA to true,
)

/**
 * Onboarding page "What FieldTick may ask for, and why". Purely informational: it never launches a system
 * permission dialog (each permission is asked later, at the moment its feature is first used).
 */
@Composable
fun PermissionsExplainerScreen(onContinue: () -> Unit, onBack: () -> Unit) {
    val optional = stringResource(R.string.jit_optional)
    FtScreenScaffold(
        title = stringResource(R.string.jit_explainer_bar),
        onBack = onBack,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp)) {
                    FtPrimaryButton(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.jit_explainer_continue))
                    }
                }
            }
        },
    ) { padding ->
        val rows = ExplainerFeatures.size + 1
        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(androidx.compose.material3.ListItemDefaults.SegmentedGap),
        ) {
            item(key = "intro") {
                Column {
                Text(
                    stringResource(R.string.jit_explainer_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() },
                )
                Text(
                    stringResource(R.string.jit_explainer_intro),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = FtSpacing.m),
                )
                }
            }
            items(ExplainerFeatures.size, key = { ExplainerFeatures[it].first.name }) { i ->
                val (feature, isOptional) = ExplainerFeatures[i]
                val t = feature.text()
                val title = stringResource(t.title)
                FtContentRow(
                    shapes = ftSegmentedShapes(i, rows),
                    leading = { FtRowIcon(t.icon) },
                    supporting = { Text(stringResource(t.why)) },
                    trailing = if (isOptional) { { Text(optional, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } } else null,
                    title = { Text(title) },
                )
            }
            item(key = "battery") {
                FtContentRow(
                    shapes = ftSegmentedShapes(rows - 1, rows),
                    leading = { FtRowIcon(Icons.Rounded.BatterySaver) },
                    supporting = { Text(stringResource(R.string.jit_explainer_battery_why)) },
                    title = { Text(stringResource(R.string.jit_explainer_battery_title)) },
                )
            }
        }
    }
}
