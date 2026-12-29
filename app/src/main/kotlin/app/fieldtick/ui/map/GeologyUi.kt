package app.fieldtick.ui.map

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.map.geology.GeologyAge
import app.fieldtick.map.geology.GeologyAnswerCache
import app.fieldtick.map.geology.GeologyIdentifier
import app.fieldtick.map.geology.GeologyRadiationHint
import app.fieldtick.map.geology.GeologyResult
import app.fieldtick.map.geology.OkHttpGeologyFetcher
import app.fieldtick.ui.map.layers.MapLayerPrefs
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import kotlin.math.roundToInt

/** What the identify card shows: nothing, a running lookup, or the answer for a tapped point. */
sealed interface GeologyCardState {
    data object Hidden : GeologyCardState
    data class Loading(val lat: Double, val lon: Double, val zoom: Int) : GeologyCardState
    data class Done(val lat: Double, val lon: Double, val zoom: Int, val result: GeologyResult) : GeologyCardState
}

/**
 * Runs the point lookups of the geology overlay. A new tap cancels the previous lookup. The request goes out only for a tap
 * made while the layer is on, and only to the geology service; answers are cached per place on disk.
 */
class GeologyIdentifyController(private val scope: CoroutineScope, private val identifier: Lazy<GeologyIdentifier>) {
    constructor(scope: CoroutineScope, identifier: GeologyIdentifier) : this(scope, lazyOf(identifier))

    var state by mutableStateOf<GeologyCardState>(GeologyCardState.Hidden)
        private set
    private var job: Job? = null

    fun identify(lat: Double, lon: Double, zoom: Int) {
        job?.cancel()
        state = GeologyCardState.Loading(lat, lon, zoom)
        job = scope.launch {
            // The identifier opens its cache directory the first time: off the main thread (StrictMode, QA pass 1)
            val id = withContext(Dispatchers.IO) { identifier.value }
            state = GeologyCardState.Done(lat, lon, zoom, id.identify(lat, lon, zoom))
        }
    }

    fun retry() {
        val s = state
        val (lat, lon, zoom) = when (s) {
            is GeologyCardState.Done -> Triple(s.lat, s.lon, s.zoom)
            is GeologyCardState.Loading -> Triple(s.lat, s.lon, s.zoom)
            GeologyCardState.Hidden -> return
        }
        identify(lat, lon, zoom)
    }

    fun dismiss() {
        job?.cancel()
        state = GeologyCardState.Hidden
    }

    companion object {
        fun create(context: Context, scope: CoroutineScope): GeologyIdentifyController {
            val app = context.applicationContext
            return GeologyIdentifyController(
                scope,
                lazy {
                    val ua = FieldTickMaps.defaultUserAgent(app)
                    val client = OkHttpClient.Builder()
                        .callTimeout(15, TimeUnit.SECONDS)
                        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", ua).build()) }
                        .build()
                    GeologyIdentifier(OkHttpGeologyFetcher(client), GeologyAnswerCache(File(app.cacheDir, "geology")))
                },
            )
        }
    }
}

/** Opacity slider of the geology layer (same behaviour as the LiDAR one: live while dragging, saved on release). */
@Composable
internal fun GeologyOpacity(opacity: Float, onLive: (Float) -> Unit, onCommit: (Float) -> Unit) {
    val glove = LocalGloveMode.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: opacity
    val percent = (shown * 100).roundToInt()
    val label = stringResource(R.string.ft_geo_opacity_label)
    Column(Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp)) {
        Text(stringResource(R.string.ft_geo_opacity, percent), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (glove) {
                IconButton(onClick = { step(shown, -0.1f, onLive, onCommit) }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.Remove, stringResource(R.string.ft_map_opacity_less))
                }
            }
            Slider(
                value = shown,
                onValueChange = { dragging = it; onLive(it) },
                onValueChangeFinished = { dragging?.let(onCommit); dragging = null },
                valueRange = MapLayerPrefs.LIDAR_MIN..1f,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = label; stateDescription = "$percent\u00A0%" },
            )
            if (glove) {
                IconButton(onClick = { step(shown, 0.1f, onLive, onCommit) }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.ft_map_opacity_more))
                }
            }
        }
    }
}

private fun step(current: Float, delta: Float, onLive: (Float) -> Unit, onCommit: (Float) -> Unit) {
    val next = (((current + delta) * 10).roundToInt() / 10f).coerceIn(MapLayerPrefs.LIDAR_MIN, 1f)
    onLive(next)
    onCommit(next)
}

/**
 * The bottom card of a tap on the geology overlay: unit name, rock types, age, short description, the radiation hint for the
 * kinds of rock prospectors look for, and where the data comes from with a link to the source record.
 */
@Composable
internal fun GeologyCard(
    state: GeologyCardState,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = Dp.Unspecified,
) {
    if (state == GeologyCardState.Hidden) return
    val found = (state as? GeologyCardState.Done)?.result as? GeologyResult.Found
    val title = found?.unit?.name ?: stringResource(R.string.ft_geo_layer_title)
    val description = stringResource(R.string.ft_geo_card_label, title)
    Card(
        modifier = modifier.heightIn(max = maxHeight).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = description },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Landscape, null, Modifier.padding(top = 2.dp, end = 10.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (found?.fromCache == true) {
                        Text(stringResource(R.string.ft_geo_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.ft_geo_close)) }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (state) {
                    is GeologyCardState.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.ft_geo_loading), style = MaterialTheme.typography.bodyMedium)
                    }
                    is GeologyCardState.Done -> when (val r = state.result) {
                        is GeologyResult.Found -> UnitBody(r, onOpenLink)
                        is GeologyResult.NoUnit -> Text(stringResource(R.string.ft_geo_none), style = MaterialTheme.typography.bodyMedium)
                        GeologyResult.Offline -> Message(R.string.ft_geo_offline, onRetry)
                        is GeologyResult.Failed -> Message(R.string.ft_geo_failed, onRetry)
                    }
                    GeologyCardState.Hidden -> Unit
                }
                Text(stringResource(R.string.ft_geo_attribution), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Message(text: Int, onRetry: () -> Unit) {
    Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_geo_retry)) }
}

@Composable
private fun UnitBody(found: GeologyResult.Found, onOpenLink: (String) -> Unit) {
    val unit = found.unit
    if (unit.lithology.isNotEmpty()) Labeled(stringResource(R.string.ft_geo_rock_types), unit.lithology.joinToString(", "))
    GeologyAge.describe(unit)?.let { Labeled(stringResource(R.string.ft_geo_age), it) }
    unit.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (GeologyRadiationHint.applies(unit)) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.ft_geo_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
    unit.sourceCredit?.let { Labeled(stringResource(R.string.ft_geo_source), it) }
    unit.sourceUrl?.let { url ->
        TextButton(onClick = { onOpenLink(url) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
            Text(stringResource(R.string.ft_geo_open_source), Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun Labeled(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
