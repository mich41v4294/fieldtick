package app.fieldtick.live.rock

import app.fieldtick.designsystem.levelColor
import app.fieldtick.model.AlarmLevel
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.live.R

/**
 * "How to measure a rock": the field version of docs/measurement/ROCK_MEASUREMENT_PROTOCOL.md, reachable from the
 * wizard and the Finds tab. [onStart] (optional) starts the wizard.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RockHelpScreen(onBack: () -> Unit, onStart: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.rh_title)) },
                subtitle = { Text(stringResource(R.string.rw_protocol)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.rw_back)) } },
                scrollBehavior = scroll,
            )
        },
        bottomBar = {
            if (onStart != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Button(
                        onClick = onStart,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).heightIn(min = 56.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.rh_start), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text(stringResource(R.string.rh_intro), style = MaterialTheme.typography.bodyLarge) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Figure(Modifier.weight(1f), stringResource(R.string.rw_geometry_specimen)) { SpecimenIllustration(stringResource(R.string.rh_fig_specimen)) }
                    Figure(Modifier.weight(1f), stringResource(R.string.rw_geometry_outcrop)) { OutcropIllustration(stringResource(R.string.rh_fig_outcrop)) }
                }
            }
            val steps = listOf(
                Triple(Icons.Rounded.Inventory2, R.string.rh_s1_title, R.string.rh_s1_body),
                Triple(Icons.Rounded.WbTwilight, R.string.rh_s2_title, R.string.rh_s2_body),
                Triple(Icons.Rounded.MyLocation, R.string.rh_s3_title, R.string.rh_s3_body),
                Triple(Icons.Rounded.TouchApp, R.string.rh_s4_title, R.string.rh_s4_body),
                Triple(Icons.Rounded.Timer, R.string.rh_s5_title, R.string.rh_s5_body),
                Triple(Icons.Rounded.Replay, R.string.rh_s6_title, R.string.rh_s6_body),
                Triple(Icons.Rounded.Compare, R.string.rh_s7_title, R.string.rh_s7_body),
            )
            steps.forEachIndexed { i, (icon, title, body) ->
                item { StepCard(i, icon, stringResource(title), stringResource(body)) }
            }
            item {
                Note(Icons.Rounded.Science, stringResource(R.string.rh_limits_title), stringResource(R.string.rh_limits_body), MaterialTheme.colorScheme.secondary)
            }
            item {
                Note(Icons.Rounded.HealthAndSafety, stringResource(R.string.rh_safety_title), stringResource(R.string.rh_safety_body), levelColor(AlarmLevel.NOTICE))
            }
        }
    }
}

@Composable
private fun Figure(modifier: Modifier, caption: String, content: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            content()
            Text(caption, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StepCard(index: Int, icon: ImageVector, title: String, body: String) {
    val shapes = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny, MaterialShapes.Cookie7Sided, MaterialShapes.Clover4Leaf)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(
                Modifier.size(52.dp).background(MaterialTheme.colorScheme.primaryContainer, shapes[index % shapes.size].toShape()),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Note(icon: ImageVector, title: String, body: String, color: Color) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = color.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(28.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
