package app.fieldtick.ui.map

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.groupui.R as G
import app.fieldtick.map.GroupMapFind
import app.fieldtick.ui.group.BlobUiState
import app.fieldtick.ui.group.GroupBlobApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/**
 * The photo of a friend's find in the map callout: the small preview that arrived with the find, and a
 * "Get full photo" button that asks for the full copy (over Wi-Fi or a hotspot unless the user insists on Nearby).
 */
@Composable
internal fun GroupPhotoBlock(find: GroupMapFind, blobs: GroupBlobApi) {
    val thumbId = find.photoThumbId ?: return
    val fullId = find.photoFullId
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val thumb by produceState<ImageBitmap?>(null, thumbId) {
        blobs.blobState(thumbId).collect { st ->
            if (st is BlobUiState.Ready && value == null) value = decode(blobs.readBlob(thumbId))
        }
    }
    val full by produceState<ImageBitmap?>(null, fullId) {
        if (fullId == null) return@produceState
        blobs.blobState(fullId).collect { st ->
            if (st is BlobUiState.Ready && value == null) value = decode(blobs.readBlob(fullId))
        }
    }
    val state by remember(fullId) { fullId?.let { blobs.blobState(it) } ?: kotlinx.coroutines.flow.flowOf(BlobUiState.Unknown) }
        .collectAsState(initial = BlobUiState.Unknown)
    var confirmNearby by rememberSaveable(find.id) { mutableStateOf(false) }
    val size = if (find.photoFullBytes > 0) Formatter.formatShortFileSize(context, find.photoFullBytes) else null
    val cd = stringResource(G.string.ft_grp_photo_cd)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val shown = full ?: thumb
        Surface(
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 220.dp).clip(RoundedCornerShape(16.dp)),
        ) {
            if (shown != null) {
                Image(
                    shown, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = cd },
                )
            } else {
                Box(Modifier.fillMaxWidth().height(96.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = cd })
                }
            }
        }
        if (fullId != null && full == null) {
            when (val st = state) {
                is BlobUiState.Downloading -> {
                    LinearProgressIndicator(progress = { st.fraction }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(G.string.ft_grp_photo_downloading, (st.fraction * 100).toInt()), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        FtTonalButton(onClick = { scope.launch { blobs.cancelBlob(fullId) } }) { Text(stringResource(G.string.ft_grp_photo_cancel)) }
                    }
                }
                BlobUiState.Queued -> Text(stringResource(G.string.ft_grp_photo_queued), style = MaterialTheme.typography.bodySmall)
                BlobUiState.WaitingForUnmetered -> {
                    Text(stringResource(G.string.ft_grp_photo_waiting), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { confirmNearby = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(G.string.ft_grp_photo_use_nearby)) }
                }
                BlobUiState.QuotaReached -> Text(stringResource(G.string.ft_grp_photo_quota), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else -> {
                    if (st == BlobUiState.Unavailable) {
                        Text(stringResource(G.string.ft_grp_photo_unavailable), style = MaterialTheme.typography.bodySmall)
                    }
                    FilledTonalButton(onClick = { scope.launch { blobs.requestBlob(fullId, allowMetered = false) } }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (size != null) stringResource(G.string.ft_grp_photo_get_full_size, size) else stringResource(G.string.ft_grp_photo_get_full))
                    }
                }
            }
        }
    }
    if (confirmNearby && fullId != null) {
        FtAlertDialog(
            onDismissRequest = { confirmNearby = false },
            title = { Text(stringResource(G.string.ft_grp_photo_nearby_title)) },
            text = { Text(stringResource(G.string.ft_grp_photo_nearby_body)) },
            confirmButton = {
                FtDialogConfirmButton(onClick = { confirmNearby = false; scope.launch { blobs.requestBlob(fullId, allowMetered = true) } }) {
                    Text(stringResource(G.string.ft_grp_photo_use_nearby))
                }
            },
            dismissButton = { FtDialogDismissButton(onClick = { confirmNearby = false }) { Text(stringResource(G.string.ft_grp_photo_cancel)) } },
        )
    }
}

private suspend fun decode(bytes: ByteArray?): ImageBitmap? = bytes?.let {
    withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
}
